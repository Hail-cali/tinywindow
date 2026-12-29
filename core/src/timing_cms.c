#include "tinywindow.h"
#include <stdlib.h>
#include <string.h>
#include <pthread.h>

/* Shared access pins slots during atomic updates and queries.
 * Rotation and reset are exclusive. Destroy once after all callers finish. */
struct tw_timing_cms {
    uint32_t   depth;
    uint32_t   width;
    uint32_t   num_slots;
    uint16_t  *counters;         /* d x w x t array, cache-line aligned */
    tw_window_t *window;
    pthread_rwlock_t advance_lock; /* protects window advance + slot clear */
};

static inline size_t counter_index(const tw_timing_cms_t *cms,
                                    uint32_t row, uint32_t col,
                                    uint32_t slot) {
    return ((size_t)slot * cms->depth + row) * cms->width + col;
}

static void clear_slot(tw_timing_cms_t *cms, uint32_t slot) {
    size_t cells = (size_t)cms->depth * cms->width;
    memset(cms->counters + slot * cells, 0, cells * sizeof(*cms->counters));
}

static void lock_current_slots(tw_timing_cms_t *cms, uint64_t now_ms) {
    pthread_rwlock_rdlock(&cms->advance_lock);
    if (!tw_window_needs_advance(cms->window, now_ms)) return;

    /* Recheck via advance after dropping the shared lock. */
    pthread_rwlock_unlock(&cms->advance_lock);
    pthread_rwlock_wrlock(&cms->advance_lock);

    uint32_t old_active = tw_window_active_slot(cms->window);
    uint32_t rotated = tw_window_advance(cms->window, now_ms);

    for (uint64_t i = 1; i <= rotated; i++) {
        uint32_t slot_to_clear = (old_active + i) % cms->num_slots;
        clear_slot(cms, slot_to_clear);
    }
}

tw_timing_cms_t *tw_tcms_create(uint32_t depth, uint32_t width,
                                 uint32_t num_slots,
                                 uint64_t slot_duration_ms) {
    if (depth == 0 || width == 0 || num_slots == 0 || slot_duration_ms == 0) {
        return NULL;
    }

    tw_timing_cms_t *cms = (tw_timing_cms_t *)malloc(sizeof(tw_timing_cms_t));
    if (!cms) return NULL;

    cms->depth = depth;
    cms->width = width;
    cms->num_slots = num_slots;

    if (pthread_rwlock_init(&cms->advance_lock, NULL) != 0) {
        free(cms);
        return NULL;
    }

    /* Overflow check: depth * width * num_slots * sizeof(uint16_t) */
    size_t total_counters = (size_t)depth * width;
    if (total_counters / depth != width ||
        total_counters > SIZE_MAX / num_slots) {
        pthread_rwlock_destroy(&cms->advance_lock);
        free(cms);
        return NULL;
    }
    total_counters *= num_slots;
    if (total_counters > SIZE_MAX / sizeof(uint16_t)) {
        pthread_rwlock_destroy(&cms->advance_lock);
        free(cms);
        return NULL;
    }
    cms->counters = (uint16_t *)tw_aligned_alloc(total_counters * sizeof(uint16_t));
    if (!cms->counters) {
        pthread_rwlock_destroy(&cms->advance_lock);
        free(cms);
        return NULL;
    }

    cms->window = tw_window_create(num_slots, slot_duration_ms);
    if (!cms->window) {
        tw_aligned_free(cms->counters);
        pthread_rwlock_destroy(&cms->advance_lock);
        free(cms);
        return NULL;
    }

    return cms;
}

void tw_tcms_destroy(tw_timing_cms_t *cms) {
    if (!cms) return;

    pthread_rwlock_destroy(&cms->advance_lock);
    tw_window_destroy(cms->window);
    tw_aligned_free(cms->counters);
    free(cms);
}

/* All sketches use the same seed, so a decision can reuse both hashes. */
typedef struct { uint64_t first, step; } key_hash_t;

static key_hash_t hash_key(const char *key) {
    key_hash_t hash;
    tw_hash128(key, 0x9747b28c, &hash.first, &hash.step);
    return hash;
}

static void record_hashed(tw_timing_cms_t *cms, key_hash_t hash, uint64_t now_ms) {
    lock_current_slots(cms, now_ms);

    uint32_t active = tw_window_active_slot(cms->window);
    for (uint32_t r = 0; r < cms->depth; r++) {
        uint64_t h = hash.first + (uint64_t)r * hash.step;
        uint32_t col = (uint32_t)(h % cms->width);
        size_t idx = counter_index(cms, r, col, active);

        uint16_t old = __atomic_load_n(&cms->counters[idx], __ATOMIC_RELAXED);
        while (old < UINT16_MAX &&
               !__atomic_compare_exchange_n(&cms->counters[idx], &old, old + 1,
                                            true, __ATOMIC_RELAXED, __ATOMIC_RELAXED)) {
            /* Retry with the observed value, stopping at saturation. */
        }
    }
    pthread_rwlock_unlock(&cms->advance_lock);
}

tw_status_t tw_tcms_record(tw_timing_cms_t *cms, const char *key, uint64_t now_ms) {
    if (!cms || !key) return TW_ERR_PARAM;
    record_hashed(cms, hash_key(key), now_ms);
    return TW_OK;
}

static uint64_t count_hashed(tw_timing_cms_t *cms, key_hash_t hash,
                             uint64_t window_ms, uint64_t now_ms) {
    lock_current_slots(cms, now_ms);

    /* Atomic reads (lock-free) */
    uint32_t active = tw_window_active_slot(cms->window);
    uint32_t query_slots = tw_window_slots_for(cms->window, window_ms);

    uint64_t min_sum = UINT64_MAX;

    for (uint32_t r = 0; r < cms->depth; r++) {
        uint64_t h = hash.first + (uint64_t)r * hash.step;
        uint32_t col = (uint32_t)(h % cms->width);

        uint64_t row_sum = 0;
        uint32_t slot = active;
        for (uint32_t s = 0; s < query_slots; s++) {
            size_t idx = counter_index(cms, r, col, slot);
            row_sum += __atomic_load_n(&cms->counters[idx], __ATOMIC_RELAXED);
            if (row_sum >= min_sum) break;
            slot = slot ? slot - 1 : cms->num_slots - 1;
        }

        if (row_sum < min_sum) {
            min_sum = row_sum;
            if (min_sum == 0) break;
        }
    }

    pthread_rwlock_unlock(&cms->advance_lock);
    return (min_sum == UINT64_MAX) ? 0 : min_sum;
}

uint64_t tw_tcms_count(tw_timing_cms_t *cms, const char *key,
                       uint64_t window_ms, uint64_t now_ms) {
    if (!cms || !key) return 0;
    return count_hashed(cms, hash_key(key), window_ms, now_ms);
}

bool tw_tcms_try_record(const tw_tcms_rule_t *rules, size_t count,
                        const char *key, uint64_t now_ms) {
    if (!rules || !count || !key) return false;
    key_hash_t hash = hash_key(key);
    for (size_t i = 0; i < count; i++) {
        const tw_tcms_rule_t *rule = &rules[i];
        if (!rule->cms || !rule->window_ms || !rule->limit) return false;
        if (count_hashed(rule->cms, hash, rule->window_ms, now_ms) >= rule->limit)
            return false;
    }
    for (size_t i = 0; i < count; i++)
        record_hashed(rules[i].cms, hash, now_ms);
    return true;
}

void tw_tcms_reset(tw_timing_cms_t *cms) {
    if (!cms) return;
    pthread_rwlock_wrlock(&cms->advance_lock);
    size_t total = (size_t)cms->depth * cms->width * cms->num_slots;
    memset(cms->counters, 0, total * sizeof(uint16_t));
    pthread_rwlock_unlock(&cms->advance_lock);
}

size_t tw_tcms_memory_usage(const tw_timing_cms_t *cms) {
    if (!cms) return 0;
    size_t counters_size = (size_t)cms->depth * cms->width
                           * cms->num_slots * sizeof(uint16_t);
    return sizeof(tw_timing_cms_t) + counters_size + tw_window_sizeof();
}
