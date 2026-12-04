#!/usr/bin/env bash

# DIST - Ubuntu Dist
# CRAN_URL - CRAN Mirror (eg https://cran.asia/)
set +x
set +a
unset GITHUB_PAT JDBC_TEST build_pat build_jdbc
DIST=$1
CRAN_URL=$2
if (( $# != 2 )) || ! IFS= read -r -d '' build_pat || ! IFS= read -r -d '' build_jdbc; then
    echo "Expected distribution, CRAN mirror and build credentials on standard input." >&2
    exit 2
fi
exec </dev/null

HOME=/root

export LANG=en_US.UTF-8
export LANGUAGE=en_US:en
export LC_CTYPE="en_US.UTF-8"
export LC_NUMERIC="en_US.UTF-8"
export LC_TIME="en_US.UTF-8"
export LC_COLLATE="en_US.UTF-8"
export LC_MONETARY=en_US.UTF-8
export LC_MESSAGES="en_US.UTF-8"
export LC_PAPER=en_US.UTF-8
export LC_NAME=en_US.UTF-8
export LC_ADDRESS=en_US.UTF-8
export LC_TELEPHONE=en_US.UTF-8
export LC_MEASUREMENT=en_US.UTF-8
export LC_IDENTIFICATION=en_US.UTF-8
export LC_ALL=en_US.UTF-8

LANG=en_US.UTF-8 locale-gen --purge en_US.UTF-8
echo -e 'LANG="en_US.UTF-8"\nLANGUAGE="en_US:en"\nLC_ALL="en_US.UTF-8"' > /etc/default/locale
LC_ALL=en_US.UTF-8 dpkg-reconfigure -f noninteractive locales

apt install -y software-properties-common
sudo add-apt-repository "deb http://archive.ubuntu.com/ubuntu $(lsb_release -sc) main universe restricted"
add-apt-repository -y ppa:openjdk-r/ppa
apt update && apt install --no-install-recommends -y openjdk-8-jdk

rm -f /usr/bin/java
update-alternatives --config java

# Doesn't work for Bionic
#sudo add-apt-repository -y ppa:deadsnakes/ppa
apt update && apt install -yf libpq-dev libgit2-dev libssh2-1-dev build-essential gcc make libcurl4-openssl-dev libssl-dev curl \
  libssh-dev libxml2-dev libdigest-hmac-perl libcairo2-dev wget unzip apt-transport-https python-dev virtualenv libgeos-dev \
  libprotobuf-dev protobuf-compiler libharfbuzz-dev libfribidi-dev libfreetype6-dev libpng-dev libtiff5-dev libjpeg-dev libsodium-dev libjq-dev \
  libopenblas-dev automake software-properties-common dirmngr cmake gfortran libbz2-dev libopenblas-dev libsecret-1-dev pciutils

wget -O ZuluJCEPolicies.zip https://cdn.azul.com/zcek/bin/ZuluJCEPolicies.zip || exit 1
echo "8021a28b8cac41b44f1421fd210a0a0822fcaf88d62d2e70a35b2ff628a8675a  ZuluJCEPolicies.zip" | sha256sum -c - || exit 1
unzip -oj ZuluJCEPolicies.zip ZuluJCEPolicies/local_policy.jar -d /usr/lib/jvm/java-8-openjdk-amd64/jre/lib/security/ || exit 1
unzip -oj ZuluJCEPolicies.zip ZuluJCEPolicies/US_export_policy.jar -d /usr/lib/jvm/java-8-openjdk-amd64/jre/lib/security/ || exit 1
rm -f ZuluJCEPolicies.zip

# Redshift Certificate Authority Bundle
wget https://s3.amazonaws.com/redshift-downloads/redshift-keytool.jar && java -jar redshift-keytool.jar -s && rm -f redshift-keytool.jar

# Installing R
wget -qO- https://cloud.r-project.org/bin/linux/ubuntu/marutter_pubkey.asc | tee -a /etc/apt/trusted.gpg.d/cran_ubuntu_key.asc
add-apt-repository "deb https://cloud.r-project.org/bin/linux/ubuntu $(lsb_release -cs)-cran40/"

# Install R 4.2.3 from sources
export R_VERSION=4.2.3
curl -O https://cran.rstudio.com/src/base/R-4/R-${R_VERSION}.tar.gz
tar -xzvf R-${R_VERSION}.tar.gz
rm -f R-${R_VERSION}.tar.gz
cd R-${R_VERSION}

./configure \
    --prefix=/opt/R/${R_VERSION} \
    --enable-R-shlib \
    --enable-memory-profiling \
    --with-blas \
    --with-lapack \
    --with-readline=no \
    --with-x=no

make
make install
# Verify R
/opt/R/${R_VERSION}/bin/R --version
ln -s /opt/R/${R_VERSION}/bin/R /usr/local/bin/R
ln -s /opt/R/${R_VERSION}/bin/Rscript /usr/local/bin/Rscript

update-alternatives --config libblas.so.3-$(arch)-linux-gnu

cd ..
rm -fr R-${R_VERSION}

# End of R installation

touch /root/.Rprofile
cat >> /root/.Rprofile <<_EOF_
local({ 
  # add MASS to the default packages, set a CRAN mirror  
  old <- getOption("defaultPackages"); r <- getOption("repos") 
  r["CRAN"] <- "$CRAN_URL"
  options(defaultPackages = c(old, "MASS"), repos = r) 
})
_EOF_

# Miniconda for Python 3.8
# Using 4.5.12 since latest version failed during installation
# https://github.com/conda/conda/issues/10143
installer=Miniconda3-4.5.12-Linux-x86_64.sh
# SHA-256 published for this release at https://repo.anaconda.com/miniconda/
installer_sha256=e5e5b4cd2a918e0e96b395534222773f7241dc59d776db1b9f7fedfcb489157a
wget -O "$installer" "https://repo.anaconda.com/miniconda/$installer" || exit 1
printf '%s  %s\n' "$installer_sha256" "$installer" | sha256sum -c - || exit 1
bash "$installer" -b -p /root/miniconda -f || exit 1
echo 'export PATH=$PATH:/root/miniconda/bin' >> /root/.bashrc
ln -s /root/miniconda/bin/conda /usr/bin/conda
ln -s /root/miniconda/bin/conda-env /usr/bin/conda-env

export PATH=$PATH:/root/miniconda/bin
conda create -y -n PLP python=3.8.3
conda install -y -n PLP -c sebp scikit-survival=0.12.0
conda install -y -n PLP -c pytorch pytorch torchvision
conda install -y -n PLP -c defaults -c conda-forge -c pytorch cython=0.29.35
conda install -y -n PLP numpy=1.19.2
rm -f /Miniconda3-4.5.12-Linux-x86_64.sh
echo 'alias python=python3' >> /root/.bashrc
alias python=python3
conda update -y -n base conda

R CMD javareconf
mkdir -p /strategus

export INSTANTIATED_MODULES_FOLDER=/strategus STRATEGUS_KEYRING_PASSWORD=strategus LIBS_FOLDER=/root/libs
for script in /root/libs/libs_{1..7}.r; do
    if [[ -n $build_pat ]]; then
        # Package installers may include authentication details in their diagnostics.
        GITHUB_PAT="$build_pat" /usr/local/bin/Rscript "$script" >/dev/null 2>&1 || {
            echo "Authenticated R package installation failed at ${script##*/}." >&2
            exit 1
        }
    else
        /usr/local/bin/Rscript "$script" || exit 1
    fi
done
unset build_pat

apt -y autoremove && rm -rf /var/lib/apt/lists/*


# Run PLP test
mkdir /opt/drivers
if [[ -z $build_jdbc ]]; then
    echo "Skipping PLP test, no JDBC connection string"
    exit 0
fi
echo "Running PLP test"
DATABASECONNECTOR_JAR_FOLDER=/opt/drivers/ JDBC_TEST="$build_jdbc" Rscript - >/dev/null 2>&1 <<'RSCRIPT'
library(DatabaseConnector)
downloadJdbcDrivers("redshift")
downloadJdbcDrivers("postgresql")
downloadJdbcDrivers("oracle")
downloadJdbcDrivers("sql server")
connectionDetails <- createConnectionDetails(dbms = "postgresql", connectionString = Sys.getenv("JDBC_TEST"), pathToDriver="/postgresql")
library(PatientLevelPrediction)
checkPlpInstallation(connectionDetails = connectionDetails, python = T)
RSCRIPT
if (( $? != 0 )); then
    echo "PLP installation test failed." >&2
    exit 1
fi
