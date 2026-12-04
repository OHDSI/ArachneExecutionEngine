# Using

sudo run_build.sh 

- -a distribution architecture **i386** or **amd64**, default is amd64
- -d Ubuntu release name, default is **trusty**, for complete list look at Ubuntu Wiki (https://wiki.ubuntu.com/Releases).
- -r Ubuntu distribution name from cran with R packages, default is the same as used for **-d**
- -b Directory where distribution build would be running
- -f Output archive filename
- -h prints usage
- -c CRAN Mirror URL
- -J Path to a file containing the optional PLP test JDBC connection string
- -P Path to a file containing the optional GitHub personal access token for R package installation
- -l Branch for R packages list in repo: https://github.com/odysseusinc/DockerEnv
- -g Path to BigQuery drivers
- -i Path to Impala drivers
- -n Path to Netezza drivers
- -v Path to Hive drivers
- -p Path to Postgresql drivers
- -s Path to Redshift drivers
- -m Path to MS SQL drivers
- -o Path to Oracle drivers
  
## Optional build credentials

Supply each value in its own single-line file outside the build directory. Use owner-readable files or CI file secrets. Pass their paths to the wrapper, for example:

```sh
sudo bash run_build.sh -P /run/secrets/github_pat -J /run/secrets/plp_jdbc
```

Omit `-P` for public package installation and omit `-J` to skip the PLP database check. When migrating an existing build, move the GitHub token from the build user's `~/.Renviron` to the token file and replace the old inline `-j` argument with `-J FILE`. Credentialed R steps report the failing step and suppress child-process output because it can contain connection details.
