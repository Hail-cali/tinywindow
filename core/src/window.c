#include "tinywindow.h"
#include <stdlib.h>

struct tw_window {
    uint32_t num_slots;
    uint64_t slot_duration_ms;
    bool initialized;
    uint32_t active_slot;       /* index of the current active slot (circular) */
    uint64_t last_advance_ms;   /* timestamp of last advance */
};

tw_window_t *tw_window_create(uint32_t num_slots, uint64_t slot_duration_ms) {
    if (num_slots == 0 || slot_duration_ms == 0) return NULL;

    tw_window_t *win = (tw_window_t *)malloc(sizeof(tw_window_t));
    if (!win) return NULL;

    win->num_slots = num_slots;
    win->slot_duration_ms = slot_duration_ms;
    win->initialized = false;
    win->active_slot = 0;
    win->last_advance_ms = 0;
    return win;
}

void tw_window_destroy(tw_window_t *win) {
    free(win);
}

uint32_t tw_window_advance(tw_window_t *win, uint64_t now_ms) {
    if (!win) return 0;

    if (!win->initialized) {
        win->initialized = true;
        win->last_advance_ms = now_ms;
        return 0;
    }

    if (now_ms <= win->last_advance_ms) {
        return 0;
    }

    uint64_t elapsed = now_ms - win->last_advance_ms;
    uint64_t steps = elapsed / win->slot_duration_ms;
    if (!steps) return 0;

    /* Consume the whole gap, retaining the partial slot. Clear at most one ring. */
    win->last_advance_ms += steps * win->slot_duration_ms;
    uint64_t rotated = steps < win->num_slots ? steps : win->num_slots;
    win->active_slot = (win->active_slot + rotated) % win->num_slots;
    return (uint32_t)rotated;
}

uint32_t tw_window_active_slot(const tw_window_t *win) {
    if (!win) return 0;
    return win->active_slot;
}

size_t tw_window_sizeof(void) {
    return sizeof(tw_window_t);
}

bool tw_window_needs_advance(const tw_window_t *win, uint64_t now_ms) {
    if (!win) return false;
    uint64_t last = win->last_advance_ms;
    if (!win->initialized) return true;           /* first call: needs initialization */
    if (now_ms <= last) return false;
    return (now_ms - last) >= win->slot_duration_ms;
}

uint32_t tw_window_slots_for(const tw_window_t *win, uint64_t window_ms) {
    if (!win) return 0;
    uint64_t slots = window_ms / win->slot_duration_ms
                   + (window_ms % win->slot_duration_ms != 0);
    return slots > win->num_slots ? win->num_slots : (uint32_t)slots;
}
