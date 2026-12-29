# Running tinywindow across pods

Each cap owns its history in one process. With a limit of three per hour,
a pair routed to three fresh pods can be admitted nine times in seconds.
Replacing one pod can allow three more. A rolling update can serve traffic
from both generations. Replica count times the limit is therefore no durable bound.

- Route on a stable hash of the same user and campaign fields across callers.
  Client IP affinity can group unrelated users behind a proxy. Scaling or losing
  a pod can still move keys. Dividing the limit by replica count penalizes sticky keys.
- Drain requests before closing the singleton. A timed-out request may already
  have recorded an impression. Retrying on another pod can admit it again.
  Dedup filters are local too. Use shared atomic state for strict quotas or idempotency.
- Size each pod for its busiest window including skew and failover. Random routing
  can expose every pod to nearly every key. Sum CounterPlan.counterBytes across
  policies, then allow for heap, stacks, direct buffers and native metadata.
  The [Spring example](../spring-boot-ad-server) budgets 96 MiB for one cap
  with 100,000 pairs and two windows. An OOM restart also loses history.

## Read-only container smoke test

From the repository root, build the [quickstart](../quickstart) for the target
architecture. It runs once and exits. Each invocation should print three true
values, false and 3. The JNI library loads directly from /app/jni.

```sh
docker build -f examples/k8s-deployment/Dockerfile -t tinywindow-smoke .
docker run --rm --read-only tinywindow-smoke
```

After making the image available to your cluster, use a Job for this test.

```yaml
apiVersion: batch/v1
kind: Job
metadata:
  name: tinywindow-smoke
spec:
  completions: 3
  parallelism: 3
  backoffLimit: 0
  template:
    spec:
      restartPolicy: Never
      containers:
        - name: app
          image: tinywindow-smoke:latest
          imagePullPolicy: IfNotPresent
          securityContext:
            readOnlyRootFilesystem: true
            runAsNonRoot: true
          resources:
            limits:
              memory: 512Mi
```
