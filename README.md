# ArachneExecutionEngine
ARACHNE Execution Engine is a component used to execute remote SQL or R code. It is used by both Arachne Data Node as well as WebAPI.

ARACHNE Execution Engine is able to use local or Docker Image/tar ball pre-built R environments to execute your R code.

## Installation
- Option 1. Build from the sources
- Option 2. [Use Docker Image](https://hub.docker.com/r/odysseusinc/execution_engine)

Build the engine with JDK 25 and Maven 3.9. The engine runs on Java 25. The shared execution-engine-commons library targets Java 8.

See the instructuction to deploy the application in combination with [ARACHNE DataNode](https://github.com/OHDSI/Arachne/wiki/Installation-using-Docker)

## Configuration

### Important configuration options

`docker.image.default` - default docker image to be used for execution. If specified, this enables docker execution support.

`docker.image.filter` - a regex used to scan for docker images to be listed. Specifying enables docker execution support and image scanning.

`docker.image.allowed-pulls` lists the additional image references the engine may pull. The configured `docker.image.default` is approved automatically. Before upgrading, add every other image that clients need the engine to download. Use the same literal reference clients submit, including the registry, port, tag or digest when present. An approved untagged name pulls only `:latest`. The discovery regex does not grant pull approval.

```yaml
docker:
  image:
    default: odysseusinc/r-hades:2023q3v3
    allowed-pulls:
      - r-base:4.4.1
      - registry.example.org:5000/ohdsi/study-r:2026q4
```

With `MISSING` or `NEVER`, an image already available on the daemon can run without a pull. With `ALWAYS` or `FORCE`, every job needs an approved pull reference, including jobs using cached images. A denied pull fails the job during initialization. The daemon administrator manages [Docker image retention](#docker-image-retention).

`docker.image.pull` - policy that defines when docker images should be pulled. The possible values are as follows:  
    `NEVER`   Never pull any images. If image does not exist in local repository, fail analysis.  
    `MISSING` If image exists in local repository, use it. Do not check for updated image.  
    `ALWAYS`  Always attempt to pull. If pull failed but image exists in local repository, proceed with that image.   
    `FORCE`   Always attempt to pull. If pull fails, analysis will fail as well, even if local image exists.  

For a development engine, set `docker.image.allowed-pulls=*` in a properties file, or use `allowed-pulls: ["*"]` under `docker.image` in YAML. This lets submitters request pulls from any registry the daemon can reach and can grow its image cache. Only a standalone `*` has wildcard meaning. The pull policy still applies, so `NEVER` continues to require a local image. Keep exact references in environments that need operator approval for each download.

`runtimeservice.dist.archive` - Default image to use for running executions

Compressed analysis submissions (`POST /api/v1/analyze` with `arachne-compressed: true`) share one extraction budget across all ZIP parts. `submission.archive.max-expanded-size` defaults to `1GB` (1 GiB) and `submission.archive.max-entries` to `10000`, including directory entries. Set these positive limits to fit the execution volume and expected study size. An over-limit request receives HTTP 413 before job admission, and the engine removes its staged and partially extracted files.

When the tarball runtime searches for a descriptor, it applies the same two configured limits in a separate pass across all ZIPs in the staged job. All entries count, including directories, skipped files and bytes after a parsed lockfile. The lookup reads one archive level and checks direct entries for `renv.lock`. A limit violation returns HTTP 413 before the R launcher starts.

SQL submissions use these positive timeouts, in seconds:

| Property | Default | Scope |
| --- | --- | --- |
| `runtime.sql.connect-timeout-seconds` | `30` | Maximum time an analysis worker waits for JDBC login. Late connections are closed. Concurrent login attempts are bounded. |
| `runtime.sql.execution-timeout-seconds` | `runtime.timeOutSec` (259200 by default) | Wall-clock limit starting when a worker takes the job. Covers login, all files and statements, and result fetching. The same limit is also requested on each JDBC statement. |
| `runtime.sql.network-timeout-seconds` | SQL execution timeout | JDBC network-response timeout after login, where supported (at most 2,147,483,647 ms). Set it above the longest expected interval without a database response. |

`POST /api/v1/abort/{id}` cancels queued or running SQL. For a running statement the engine requests JDBC cancellation, then aborts the connection if execution is still running one second later. The terminal outcome follows JDBC cleanup: explicit cancellation reports `ABORTED`, and an engine deadline reports `EXECUTE` with a timeout error. Stopped SQL jobs and failed JDBC logins skip optional CDM metadata collection. JDBC timeout and connection errors also suppress the metadata reconnect. Database-side termination depends on the JDBC driver and database. Previously committed statements remain committed.

For Docker-hosted R, `runtime.timeOutSec` starts when the container starts. At the deadline the engine requests a stop and waits for Docker to confirm termination. The job reports an `EXECUTE` error with the timeout duration. Explicit cancellation still reports `ABORTED`.

`runtime.local=true` runs all R submissions with the host's `Rscript`, including submissions that specify a Docker image or tarball descriptor. Put `Rscript` on the engine process's `PATH` and configure a writable `analysis.dir`. Local mode requires no Docker daemon, `analysis.mount`, or runtime archive. The default is `false`.

`docker.enable` - outdated option. This is only kept for backward compatibility with implementations that don't support dynamic mode detection. 

### Connecting to a remote Docker daemon

The engine requires TLS for every `tcp://` Docker endpoint, including loopback. Before upgrading a deployment that uses plaintext TCP, enable mutual TLS on the daemon and configure the engine, or switch to a local Unix socket.

For a daemon configured with mutual TLS, mount the client certificate directory read-only into the engine and configure the daemon endpoint and certificate path:

```yaml
docker:
  host: tcp://docker.internal:2376
  cert-path: /run/secrets/docker-client
```

The directory must contain the trusted daemon CA (`ca.pem`), client certificate (`cert.pem`), and client private key (`key.pem`). Use a hostname covered by the daemon certificate. The engine enables TLS verification when `docker.cert-path` (also accepted as `docker.certPath`) is set. The daemon must be able to bind-mount each job directory at `analysis.mount` and see the same files the engine stages under `analysis.dir`.

You can also configure docker-java with `DOCKER_HOST`, `DOCKER_TLS_VERIFY=1`, and `DOCKER_CERT_PATH`. For the local Unix socket, keep the existing socket mount and omit the TLS settings.

### Docker image retention

A completed Docker R job releases its container. Its image stays in the daemon's cache for future runs. With a mutable tag, repeated pulls under `ALWAYS` or `FORCE` can leave older versions on disk. For the commands below, set `ctx` to the Docker CLI context for the engine's Unix socket or remote TLS endpoint.

* **Fetch a pinned release on demand (`MISSING`).** Set `HADES_IMAGE` in the engine environment to the full `repository@sha256:digest` reference from the approved release. The configuration below makes that exact reference the default and approves it for pulling. The first job pulls it if absent and subsequent jobs reuse it. For additional releases, put their full digest references in `docker.image.allowed-pulls` and have clients submit those exact strings. Roll out a new digest explicitly when updating HADES. [Pulling by digest](https://docs.docker.com/reference/cli/docker/image/pull/#pull-an-image-by-digest-immutable-identifier)

  ```yaml
  docker:
    image:
      default: "${HADES_IMAGE}"
      pull: MISSING
  ```

* **Pre-provision the release (`NEVER`).** Set the same default and change `pull` to `NEVER`. Before routing jobs, run `docker --context "$ctx" image pull "$HADES_IMAGE"` as the daemon administrator and verify it with `docker --context "$ctx" image inspect "$HADES_IMAGE"`. Use the same digest in the operator shell and engine configuration. Provision every daemon that can receive jobs, including replacements. A missing reference fails the job during initialization. Keep any required rollback digest available.

**Inspect the daemon used by the engine.** Compare the context endpoint with the deployment configuration before provisioning or removing images. For a Kubernetes deployment, the Docker R daemon may be separate from the node's container runtime.

```sh
docker context inspect "$ctx" --format '{{.Endpoints.docker.Host}}'
docker --context "$ctx" system df -v
docker --context "$ctx" image ls --digests --no-trunc
```

Use the shared and unique size columns to estimate what removing an image could reclaim. Shared layers remain while other images reference them. Zero containers can also mean a pre-provisioned runtime is waiting for its next job. [Docker disk usage](https://docs.docker.com/reference/cli/docker/system/df/)

**Retire one reference at a time on a shared daemon.** Set `retired_image` to the exact repository tag or digest being retired. Switch consumers to the replacement, let queued and running jobs finish, and confirm with other daemon users that scheduled jobs, restarts and rollbacks no longer need it. Update any engine default or pull approval that still selects the retired release so a later job cannot pull it back. Check running and stopped containers with `docker --context "$ctx" container ls -a --filter "ancestor=$retired_image"`.

Once the reference is clear, run `docker --context "$ctx" image rm "$retired_image"` without force. If Docker reports a conflict, inspect the remaining references before proceeding. Recheck `docker --context "$ctx" system df -v` afterward. Avoid daemon-wide prune commands in engine job cleanup. In particular, `docker image prune -a` can remove another service's preloaded images between runs. [Image removal](https://docs.docker.com/reference/cli/docker/image/rm/) · [Image pruning scope](https://docs.docker.com/reference/cli/docker/image/prune/)

### Docker R resource limits

Each Docker-hosted R analysis runs with the following limits. Set them in the engine deployment to suit the largest study and the number of analyses that share the Docker host. The engine applies them when creating the container and checks the daemon's recorded settings before starting R.

| Property | Default | Meaning |
| --- | --- | --- |
| `docker.resources.cpus` | `1` | CPU capacity in cores, including fractions such as `0.5`. Docker throttles work above this rate. |
| `docker.resources.memory` | `8GB` | Hard memory limit per container. Spring interprets `GB` as GiB. |
| `docker.resources.swap` | `0B` | Additional swap beyond the memory limit. Zero disables container swap. |
| `docker.resources.pids` | `512` | Maximum tasks in the container, including threads and child processes. |

For example, `DOCKER_RESOURCES_MEMORY=16GB` and `DOCKER_RESOURCES_SWAP=2GB` request 16 GiB of RAM and a combined RAM and swap ceiling of 18 GiB. The Docker host must support the requested controls. A memory-limit kill ends the analysis with an execution error.

### Tarball R resource limits

Before upgrading a deployment that runs tarball R, provision a writable, delegated Linux cgroup v2 subtree. Every tarball job gets its own child cgroup, including runtime extraction, the launcher and R subprocesses. The engine sets and reads back the limits before launching the job. A missing delegation or controller prevents tarball execution. Docker R and local R have separate launch paths.

| Property | Default | Meaning |
| --- | --- | --- |
| `tarball.resources.parent` | `/sys/fs/cgroup/arachne-jobs` | Absolute path to the engine's delegated job subtree. |
| `tarball.resources.cpus` | `1` | CPU capacity in cores, e.g. `0.5`. The kernel throttles the group above this rate. |
| `tarball.resources.memory` | `8GB` | Hard RAM budget for the group, including charged file cache. A job-level OOM kill reports an execution error. |
| `tarball.resources.swap` | `0B` | Additional swap available to the job. Zero disables swap. |
| `tarball.resources.pids` | `512` | Maximum tasks in the group. Threads count toward this limit. |

Use whole MiB or GiB for memory and swap so the kernel can represent the limits in pages. Size the parent for the engine and concurrent jobs. Ancestor limits still apply. The deployment must support `cgroup.kill`, memory and swap accounting, and writable `cpu`, `memory` and `pids` controllers. Keep the engine in a sibling leaf and permit it to move its launcher into each new job group. The analysis jail must hide writable cgroup files, and any custom launcher must keep workers in the inherited cgroup.

For example, the following initialization runs **inside a freshly delegated subtree** with the startup shell as its only process. Set `delegation` to that subtree's mount point. The same shell must subsequently `exec` the engine so the JVM inherits the engine leaf.

```sh
set -eu
mkdir "$delegation/engine" "$delegation/arachne-jobs"
echo "$$" > "$delegation/engine/cgroup.procs"
echo '+cpu +memory +pids' > "$delegation/cgroup.subtree_control"
echo '+cpu +memory +pids' > "$delegation/arachne-jobs/cgroup.subtree_control"
export TARBALL_RESOURCES_PARENT="$delegation/arachne-jobs"
```

With Docker or Kubernetes, arrange delegation through the host or container runtime and expose only the engine's assigned subtree for writing. The standard read-only cgroup mount in a pod cannot enforce these per-job settings. [Linux cgroup v2 delegation](https://docs.kernel.org/admin-guide/cgroup-v2.html#delegation)

### Tarball R launcher environment

The host launcher starts with an engine-defined executable search path and locale. The engine sends the analysis ID, database connection and schema fields, and supported driver settings on stdin for the R worker. Request values never configure the host launcher. Docker and local R use their own runtime environments.

If you configure `runtimeservice.dist.jail-sh`, update that script before upgrading. The first three arguments are the job directory, entry filename, and archive. The fourth is the engine-provided Bash worker bootstrap. Preserve stdin during setup, then invoke the bootstrap **inside the isolated environment** with the R entry path as its first argument. Stdin carries UTF-8 `NAME=value` records terminated by NUL, followed by an empty record. See `jail-schroot.sh` for the supported custom launcher.

The bundled Linux launcher extracts each administrator-provided archive beside the job directory. It mounts the job at `/work` in a private mount namespace. Use relative paths for submitted files and outputs. The worker has a temporary writable home and runs with the engine's numeric UID and primary GID when these are nonzero. A root engine runs R as `65534:65534`. The launcher clears inherited supplementary groups and enables Linux no-new-privileges before entering the archive. Install R packages and JDBC drivers at locations readable by the worker.

For the supplied schroot launcher, configure `ee-r-env` to expose the job directory and allow the engine to start a session as its service account (as `nobody` when the engine runs as root). The environment needs Bash, GNU core utilities and util-linux `setpriv`. Configure `cleanup-schroot.sh` as its cleanup script. Custom launchers must drop privileges before invoking the bootstrap.

### Engine listener and certificate migration

HTTPS is enabled by default on port 8888. Before upgrading an engine that serves HTTPS directly, provision a new private key and a certificate whose DNS names match the engine URL used by DataNode or WebAPI. Mount the certificate chain and key read-only (for example, from a Kubernetes TLS Secret) and configure the engine:

```yaml
server:
  ssl:
    enabled: true
    certificate: file:/run/secrets/engine-tls/tls.crt
    certificate-private-key: file:/run/secrets/engine-tls/tls.key
```

For an existing PKCS#12 identity, use `server.ssl.key-store`, `server.ssl.key-store-type=PKCS12`, and `server.ssl.key-store-password` supplied from a deployment secret. Configure DataNode, WebAPI, and HTTPS health checks to trust the issuer and use the matching service hostname. If clients pinned the old bundled certificate, roll out trust for the new identity before switching the engine and remove the old pin after the switch. Treat the previously distributed private key as public.

If TLS terminates at a reverse proxy or the engine uses HTTP on a private Kubernetes or Docker network, set `SERVER_SSL_ENABLED=false` and configure the upstream to use HTTP on port 8888. The engine can remain reachable only within that network. Direct HTTPS startup requires a deployment identity. Outbound callback trust has its own configuration below.

### Sample options for creating a container for running locally

The options below assume the tarball cgroup delegation described above and enable both tarball and Docker execution.

    --rm                                                             // Remove on exit
    -p 127.0.0.1:8888:8888                                           // Bind the local demo to loopback
    -e SERVER_SSL_ENABLED=false                                      // Use HTTP for this local demo
    --add-host=host.docker.internal:host-gateway                     // Allow access to DB running on host bare
    -e RUNTIMESERVICE_DIST_ARCHIVE=/dist/r_base_focal_amd64.tar.gz   // Name of the default execution environment  
    -v ~/R-environments:/runtimes                                    // Mount host directory volume 
    --privileged                                                     // Allow spawning other containers 
    -v /var/run/docker.sock:/var/run/docker.sock                     // Mount socket to connect to host Docker from inside container 
    -v ~/executions:/etc/executions                                  // Mount host directory /etc/ee to volume /etc/executions in container to hold executions 
    -e DOCKER_IMAGE_DEFAULT=odysseusinc/r-hades:latest               // Default image to use for running executions
    -e DOCKER_IMAGE_FILTER="odysseusinc/r-hades(.+)"                 // Filter to scan for docker images.
    -e ANALYSIS_MOUNT=/etc/ee                                        // Provide container location of the host directory for executions to allow mounting it spawn Docker containers
    -e DOCKER_REGISTRY_URL=...                                       // (Optional) url to Docker registry for pulling image runtime files
    -e DOCKER_REGISTRY_USERNAME=...                                  // (Optional) username to connect to Docker registry
    -e DOCKER_REGISTRY_PASSWORD=...                                  // (Optional) password to connect to Docker registry

### Callbacks to DataNode and WebAPI

DataNode or WebAPI supplies the engine with `updateStatusCallback` and `resultCallback` URLs. Use addresses that resolve **from the engine**. When the services communicate over HTTP inside a Kubernetes cluster or a shared Docker network, use the internal service DNS name, port, and existing callback path. HTTP callbacks need no certificate configuration. The engine can stay private.

Before upgrading, register the origins used by your asynchronous submitters in the engine configuration. An origin consists of the scheme, DNS name (or IP address), and port. Each registered origin permits callback paths on that service. Use DNS names controlled by the deployment. For example:

```yaml
callback:
  allowed-origins:
    - http://datanode.ohdsi.svc.cluster.local:8080
    - https://webapi.ohdsi.svc.cluster.local
```

For Docker Compose, the equivalent engine environment setting is `CALLBACK_ALLOWEDORIGINS=http://datanode:8080,http://webapi:8080`. Use the actual service ports. The engine returns HTTP 400 before accepting an asynchronous job if either callback destination is missing or unregistered. An empty list permits synchronous analyses only. Callback endpoints must accept POST directly and return a 2xx response. The engine does not follow redirects.

For failed result callbacks, engine logs identify the job, retry attempt, and HTTP status or transport exception type. The engine suppresses HTTP client trace output during callback exchanges because callback URLs can carry credentials.

For HTTPS callbacks, the engine verifies the server certificate chain and the hostname by default. A certificate issued by a CA already trusted by the engine JVM needs no additional configuration. On upgrade, remove any explicit `server.ssl.strictMode=false` override to enable verification. The engine's own listener TLS is configured separately with `server.ssl.enabled`.

If DataNode, WebAPI, or their TLS-terminating proxy uses a private CA:

1. Obtain the public CA certificate in PEM format from the operator. Make sure the endpoint serves its intermediate certificates and that its certificate has a DNS subject alternative name matching the hostname in the callback URL. For example, a URL using `webapi.ohdsi.svc.cluster.local` needs a certificate valid for that name.
2. Mount the CA file read-only into the engine container, for example at `/etc/arachne/tls/callback-ca.pem`. A Kubernetes ConfigMap or a Docker read-only bind mount works. The engine only needs public certificates for server verification.
3. Set the following in the engine's Spring configuration and restart it. The `callbacks` bundle supplies the trust anchors for HTTPS callbacks to **both** DataNode and WebAPI. If their issuers differ, include the required roots for both endpoints in the PEM file.

```yaml
spring:
  ssl:
    bundle:
      pem:
        callbacks:
          truststore:
            certificate: file:/etc/arachne/tls/callback-ca.pem
```

The equivalent engine environment variable is `SPRING_SSL_BUNDLE_PEM_CALLBACKS_TRUSTSTORE_CERTIFICATE=file:/etc/arachne/tls/callback-ca.pem`. Submit an asynchronous analysis and confirm the receiving application gets its status updates and final result.

### Result files

Synchronous responses and both callback formats use the same job-relative files. Comma-separated `resultExclusions` accept literal paths and Ant-style globs. Filtering also applies to the entries of ZIP result files. Hidden paths, JARs, `renv` directories, and filesystem links are omitted. Multipart files keep their basename and ZIP delivery preserves relative paths.

By default, the engine deletes each job workspace under `analysis.dir` after the synchronous download finishes or the client disconnects, after callback delivery finishes, or when a staged submission is rejected. Set `submission.cleanupResults=false` to retain these workspaces for inspection. Temporary response files and incomplete uploads are always removed.

### Per-job workspace disk quotas

On Linux, mount one dedicated, fixed-capacity filesystem per job slot under `analysis.dir`. Configure a comma-separated list of relative mount paths. For example, with two independently provisioned volumes mounted at `/jobs/a` and `/jobs/b`, use the following engine properties.

```properties
analysis.dir=/jobs
submission.workspace.slots=a,b
submission.workspace.max-size=10GB
submission.workspace.max-inodes=1000000
submission.cleanupResults=true
```

The example limits are the default maximum accepted capacities per slot. The filesystem enforces its actual byte and inode limits on every write. The engine checks both capacities at startup using Linux GNU `/usr/bin/stat` and rejects ordinary directories, shared devices and oversized mounts. With no slots or limits configured, existing deployments continue to use their shared workspace directory.

Use fixed-size disk-backed volumes with finite inode counts for large studies. Provision storage for the sum of all slots and size each for inputs, expanded archives, temporary files, output and, for tarball R, the extracted runtime. A Linux tmpfs mounted with explicit `size` and `nr_inodes` options also works for small jobs. In Kubernetes, verify the mounted filesystem's actual capacity and inode count inside the engine pod. A pod ephemeral-storage limit alone does not provide per-job isolation. For Docker R the daemon must see the same mounts under `analysis.mount`.

Each staged, queued, running or delivering submission holds one slot. If they are all occupied, submission returns HTTP 503. When a job fills its filesystem, the engine checks for exhaustion once a second during execution and again on completion. It requests cancellation of a still-running job, reports failure and skips partial results. For tarball R, the engine also checks before jail cleanup. Its R startup profile records filesystem exhaustion during an R error so releasing R session temporary files on exit cannot hide that observation. A synchronous request receives HTTP 507. Size the slot count for the number of submissions the deployment should accept concurrently, including slow downloads and callbacks.

Slot leases survive an engine crash. If cleanup leaves a `lease` directory, first confirm that the owning job, its runtime and result delivery have stopped before clearing its files and lease. Servlet multipart spooling, result delivery and writes outside the workspace use separate storage. Configure the shared result-staging budget below and size the servlet temporary volume independently.


### Result delivery storage

The engine stages a private copy of the selected files for delivery. Synchronous downloads, plain callbacks and compressed callbacks share one directory and one byte budget per engine instance. The analysis filesystem must provide Java secure directory streams (available with the default Linux and macOS providers). Result collection reports an error on providers without this capability, including native Windows.

| Engine property | Default | Scope |
| --- | --- | --- |
| `submission.results.staging-directory` | `${java.io.tmpdir}/arachne-result-staging` | Dedicated engine-owned directory for result copies, synchronous stdout, ZIP filtering and callback ZIP parts. |
| `submission.results.staging-budget` | `8GB` (8 GiB) | Aggregate staging capacity across active deliveries. |
| `submission.results.max-size` | `1GB` (1 GiB) | Combined bytes of selected files and retained UTF-8 stdout per delivery. Both the input to compression and the resulting ZIP parts must fit. |
| `submission.results.max-concurrent-snapshots` | `4` | Shared across synchronous downloads and plain or compressed callbacks. A slot stays occupied through delivery, including callback retries. |
| `submission.results.max-stdout-chars` | `65536` | Maximum UTF-16 code units retained per job log. When the prefix fills, a truncation marker is included within the limit. The analysis continues. |
| `submission.results.max-zip-entries` | `10000` | Total entries across selected result ZIPs, counted before filtering excluded entries. |
| `submission.results.max-zip-metadata-size` | `4MB` (4 MiB) | Total bytes from the start of each selected ZIP’s central directory to the end of its file, including ZIP64 end records and archive comments. |

Set `submission.results.staging-directory` to a directory outside the job workspaces, for example `/var/lib/arachne/delivery`. Give each replica its own directory on storage that supports file locking. On POSIX the engine must own the directory and be its only writer. The engine creates a missing directory and holds `.engine.lock` while running. At startup it subtracts bytes left in `ee-results-*` directories after an interrupted process and caps new reservations at the volume's usable space. Remove stale snapshots while that engine is stopped.

Staged file bytes count as they are written. Producing a callback ZIP charges both the snapshot and every ZIP part through the last retry. Filtering entries from an existing result ZIP reserves temporary space for the rewrite before it starts. Size the volume for filesystem overhead and inode usage as well as the byte budget. Use a dedicated bounded filesystem when the deployment needs a hard physical limit.

Exhausting the shared budget returns HTTP 507 for a synchronous download. A callback reports `FAILED` with the staging-budget reason and no file parts. A completed download, client disconnect or final callback attempt releases the reservation after the files are deleted. If cleanup fails, the engine keeps the reservation and logs the directory for inspection.

All limits must be positive. Exceeding either ZIP metadata limit follows the same failure and cleanup behavior as exceeding the result size limit. The engine checks result size when collecting the completed workspace. Size the analysis volume separately for files produced while jobs run. A synchronous request receives HTTP 413 if its result exceeds the size limit, or HTTP 503 if every snapshot slot is occupied. Asynchronous callers receive a `FAILED` result callback with the reason and no files in either case.


### Verifying the configuration

On startup, the list of descriptors and docker images is printed in logs for the ease of verification: 

      2024-09-24 11:38:05.085  INFO : Refreshed TARBALL descriptors (4)
      2024-09-24 11:38:05.086  INFO : TARBALL descriptor [Default] (Default runtime) -> [r_base_focal_amd64.tar.gz]
      2024-09-24 11:38:05.086  INFO : TARBALL descriptor [hades_0.0.1] (Runtime for Hades 1.13.0) -> [r_base_focal_descriptor_hades_1.13.0_amd64.tar.gz]
      2024-09-24 11:38:05.086  INFO : TARBALL descriptor [descriptor_strategus_0.0.6] (Runtime for Strategus 0.0.6) -> [r_base_focal_descriptor_strategus_0.0.6_amd64.tar.gz]
      2024-09-24 11:38:05.487  INFO : Refreshed DOCKER images (4)
      2024-09-24 11:38:05.488  INFO : DOCKER image [null]: [odysseusinc/r-hades:2023q3v3]
      2024-09-24 11:38:05.487  INFO : DOCKER image [sha256:6e00765224ef2388124ab1671491ab6f20a7311f3511dce8d7fbf8d4723f817f]: [odysseusinc/r-hades:2023q3v3, odysseusinc/r-hades:latest]
      2024-09-24 11:38:05.487  INFO : DOCKER image [sha256:2d3be87a6dba17c22b5f713aa312f92af25b9a42bdaae8d3a8d21ba278015c54]: [odysseusinc/r-hades:2023q3v2]
      2024-09-24 11:38:05.488  INFO : DOCKER image [sha256:1d5e30e6cf52d27fabcff618f3d2a61b766ed792f4d585dc2127ac2f3d993699]: [odysseusinc/r-hades:2023q3]

## JDBC drivers and Maven profiles

The default engine includes PostgreSQL, Amazon Redshift, Microsoft SQL Server, jTDS and Oracle JDBC. Microsoft’s driver enables TLS certificate validation by default. For `jdbc:sqlserver:` connections, configure a trusted issuing CA and use a hostname covered by the server certificate. The legacy `jdbc:jtds:` URL selects jTDS.

Select optional drivers from the repository root, for example:

```bash
mvn -Pdatabricks,snowflake -DskipDockerBuild=true clean verify
```

| Maven profile | Driver and setup |
| --- | --- |
| `databricks` | Downloads the official Databricks JDBC driver from Maven Central. Submit analyses with the `SPARK` data source type and either a `jdbc:databricks:` or legacy `jdbc:spark:` URL. |
| `spark` | Uses the legacy Simba driver (2.6.40.1071) supplied as `/databricks/DatabricksJDBC42.jar`. Set `spark.classpath` for another directory. Choose either `spark` or `databricks` for each engine build because the two drivers register the same JDBC class. |
| `snowflake` | Downloads Snowflake JDBC 5 with native libraries for supported 64-bit Linux, macOS and Windows systems. The engine process needs a writable temporary directory from which it can load native code. |
| `hive` | Downloads the Apache HiveServer2 standalone JDBC client from Maven Central. |
| `bigquery` | Uses the Simba BigQuery JDBC driver. Run `mvn -f drivers/bigquery/pom.xml install` once before building the engine with this profile. Use the same Maven local repository for both commands. |
| `impala` | Supply Cloudera’s 2.6.42.1076 `ImpalaJDBC42.jar` in `/impala` or set `impala.classpath`. |
| `netezza` | Supply the IBM driver distributed with your Netezza client. The profile defaults to `/netezza/nzjdbc-1.0.jar`. The `1.0` is a local Maven label. Override `netezza.classpath` and `netezza.version` for another directory or label. |

For Spark, Impala and Netezza, initialize the local driver artifact before the first package build. For example:

```bash
mvn -pl engine -Pimpala -Dimpala.classpath=/path/to/driver initialize
mvn -Pimpala -Dimpala.classpath=/path/to/driver clean install
```

The packaged executable sets the Java 25 options used for Databricks Arrow and Snowflake native access when those profiles are enabled. R analyses load their own JDBC drivers from the runtime’s `JDBC_DRIVER_PATH`. Update the driver files in each R environment separately.

Hive JDBC connections use the optional `hive` driver profile. The legacy Hive MPP bulk loader has been retired. When upgrading, remove `bulkload.enableMPP`, `bulkload.hive.*`, and their SSH credentials from deployment configuration, environment variables, and secret mounts. Local R processes inherit the engine's host environment.


## CDM version detection

When CDM metadata is requested, the engine writes the detected schema version to `cdm_version.txt`. It checks table and column names against the OHDSI SQL Server DDL, the source dialect for SqlRender translation. A complete 5.4 schema reports `V5_4`. A schema that also contains the 5.5 tables and columns reports `V5_5`. [5.4 SQL Server DDL](https://github.com/OHDSI/CommonDataModel/blob/v5.4.3/inst/ddl/5.4/sql_server/OMOPCDM_sql_server_5.4_ddl.sql) · [5.5 SQL Server DDL](https://github.com/OHDSI/CommonDataModel/blob/v5.5.0/inst/ddl/5.5/sql_server/OMOPCDM_sql_server_5.5_ddl.sql)

## Running tests

Before running tests it's required to prepare CDM database version 5.0 or newer.
Run tests command should include CDM database connection parameters like shown below:

```bash
mvn -Dcdm.jdbc_url=jdbc:postgresql://localhost/synpuf -Dcdm.username=postgres -Dcdm.password=postgres test
```  

If deployed to DBMS other than PostgreSQL point one 
of the following dbms types with `cdm.dbms` parameter:
- postgresql
- sql server
- pdw
- redshift
- oracle
- implala
- bigquery
- netezza
- snowflake
- spark

## Process R files with Docker (locally)

- You can use the following template for testing purposes:

```bash
curl --location 'http://localhost:8888/api/v1/analyze' \
--header 'arachne-compressed: false' \
--header 'arachne-waiting-compressed-result: false' \
--header 'arachne-attach-cdm-metadata: true' \
--header 'arachne-result-chunk-size-mb: 10485760' \
--form 'analysisRequest="{
      \"id\": 123,
      \"executableFileName\": \"main.R\",
      \"dataSource\": {
      \"id\": 123,
      \"name\": \"Data Source\",
      \"url\": \"https://test.com"
      },
      \"requested\": \"2023-12-19T10:00:00Z\",
      \"requestedDescriptorId\": \"789\",
      \"resultExclusions\": \"exclude_result1,exclude_result2\",
      \"dockerImage\": \"r-base\",
      \"callbackPassword\": \"callback-password\",
      \"updateStatusCallback\": \"https://callback-url.com/update\",
      \"resultCallback\": \"https://callback-url.com/result\"
      }";type=application/json' \
--form 'file=@"/Downloads/main.R"' \
--form 'container="r-base"'
```  
