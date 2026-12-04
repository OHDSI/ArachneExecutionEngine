#!/usr/bin/env bash

set +x
set +a
unset GITHUB_PAT JDBC_TEST

# DIST - Ubuntu Dist
# CRAN_URL - CRAN Mirror (eg https://cran.asia/)
# LIBS_BRANCH - branch for R packages list in repo: https://github.com/odysseusinc/DockerEnv

DIST=focal
CRAN_DIST=
ARCH=amd64
BUILD_PATH=./dist
WS=`dirname $0`
CRAN_URL=
LIBS_BRANCH=
pat_file=
jdbc_file=

BQ_PATH=../extras/bigquery/
IMPALA_PATH=../extras/impala/
NETEZZA_PATH=../extras/netezza/
HIVE_PATH=../extras/hive/
POSTGRESQL_PATH=../extras/postgresql/
REDSHIFT_PATH=../extras/redshift/
ORACLE_PATH=../extras/oracle/
MSSQL_PATH=../extras/mssql/
SNOWFLAKE_PATH=../extras/snowflake/
SPARK_PATH=../extras/spark/

function print_help {
	echo "Usage: run_build.sh [OPTIONS]"
	echo "Available options are:"
	echo -e "  -a i386|amd64 \tDistribution architecture, default is amd64"
	echo -e "  -d DIST_NAME \t\tUbuntu distribution name, e.g. trusty or xenial, default is focal"
	echo -e "  -r R_DIST_NAME \t\tUbuntu distribution name from cran with R packages, default is the same as used for DIST_NAME"
	echo -e "  -b BUILDDIR \t\tDirectory where distribution build would be running"
	echo -e "  -c CRAN_URL \t\tCRAN Mirror (eg https://cran.asia/)"
	echo -e "  -J FILE \t\tFile containing the optional PLP test JDBC connection string"
	echo -e "  -l LIBS_BRANCH \t\tBranch for R packages list in repo: https://github.com/odysseusinc/DockerEnv"
	echo -e "  -f FILE \t\tOutput archive filename"
	echo -e "  -g PATH \t\tPath to BigQuery drivers"
	echo -e "  -i PATH \t\tPath to Impala drivers"
	echo -e "  -n PATH \t\tPath to Netezza drivers"
	echo -e "  -v PATH \t\tPath to Hive drivers"
	echo -e "  -p PATH \t\tPath to Postgresql drivers"
	echo -e "  -s PATH \t\tPath to Redshift drivers"
	echo -e "  -m PATH \t\tPath to MS SQL drivers"
	echo -e "  -o PATH \t\tPath to Oracle drivers"
	echo -e "  -w PATH \t\tPath to Snowflake drivers"
	echo -e "  -k PATH \t\tPath to Spark drivers"
	echo -e "  -P FILE \t\tFile containing the optional GitHub token for R package installation"
	echo -e "  -h \t\t\tPrints this"
}

OPTIND=1
while getopts ":a:d:r:c:j:J:P:l:b:f:hg:i:n:v:p:s:m:o:w:k:u:t:" opt; do
	case $opt in 
		a)
			ARCH=$OPTARG
			;;
		d)	
			DIST=$OPTARG
			;;
		r)
			CRAN_DIST=$OPTARG
			;;
		c)
			CRAN_URL=$OPTARG
			;;
        J) jdbc_file=$OPTARG ;;
        P) pat_file=$OPTARG ;;
        j|u|t)
            echo "Inline credential options have been retired. Use -J FILE for JDBC or -P FILE for GitHub." >&2
            exit 2
            ;;
		l)
			LIBS_BRANCH=$OPTARG
			;;
		b)
			BUILD_PATH=$OPTARG
			;;
		f)
			ARCHIVE=$OPTARG
			;;
		h)
			print_help
			exit 0
			;;
		g)
		    BQ_PATH=$OPTARG
		    ;;
		i)
		    IMPALA_PATH=$OPTARG
		    ;;
		n)
		    NETEZZA_PATH=$OPTARG
		    ;;
		p)
		    POSTGRESQL_PATH=$OPTARG
		    ;;
		s)
		    REDSHIFT_PATH=$OPTARG
		    ;;
		m)
		    MSSQL_PATH=$OPTARG
		    ;;
		o)
		    ORACLE_PATH=$OPTARG
		    ;;
		w)
		    SNOWFLAKE_PATH=$OPTARG
		    ;;
		k)
        SPARK_PATH=$OPTARG
        ;;
		\?)
			echo "Invalid option: -$OPTARG" >&2
			exit 1
			;;
		:)
			echo "Option -$OPTARG requires an argument." >&2
			exit 1
			;;
	esac
done

for secret_file in "$pat_file" "$jdbc_file"; do
    if [[ -n $secret_file && ( ! -f $secret_file || ! -r $secret_file ) ]]; then
        echo "Build credential file must be a readable regular file." >&2
        exit 2
    fi
done

# Send two NUL-terminated fields to the installer. Only file paths occur in command arguments.
send_build_credentials() {
    local file value
    for file in "$pat_file" "$jdbc_file"; do
        value=
        if [[ -n $file ]]; then
            value=$(cat -- "$file") || return 1
            value=${value%$'\r'}
            if [[ -z $value || $value == *$'\n'* ]]; then
                echo "Build credential file must contain one nonempty line." >&2
                return 1
            fi
        fi
        printf '%s\0' "$value" || return 1
    done
}

if [[ -z $CRAN_DIST ]]; then
  CRAN_DIST=$DIST-cran40
fi

if [[ -z $ARCHIVE ]]; then
	ARCHIVE=../r_base_${DIST}_${ARCH}.tar.gz
fi

if [[ -z $CRAN_URL ]]; then
  echo "CRAN_URL is not set, using default one: https://cran.asia/"
  CRAN_URL="https://cran.asia/"
fi

if [[ -z $LIBS_BRANCH ]]; then
  echo "LIBS_BRANCH is not set, using default one: master"
  LIBS_BRANCH="master"
fi

if [[ ! -d $BUILD_PATH ]]; then
	mkdir -p $BUILD_PATH
fi

if [[ "$(ls -A $BUILD_PATH)" ]]; then
	echo "$BUILD_PATH is not empty, woun't continue"
	exit 1
fi

echo "Starting build distribution."
echo "Release: $DIST $ARCH"
echo "Build dir: $BUILD_PATH"
echo "Output file: $ARCHIVE"
echo ""

# Download libs from GitHub repo
if [[ -f "libs/libs_1.r" ]]; then
    rm -f "libs/libs*.r"
fi

mkdir libs
curl https://raw.githubusercontent.com/odysseusinc/DockerEnv/$LIBS_BRANCH/libs/additional/moduleSpecification.json -o libs/additional/moduleSpecification.json
curl https://raw.githubusercontent.com/odysseusinc/DockerEnv/$LIBS_BRANCH/libs/libs_1.r -o libs/libs_1.r
curl https://raw.githubusercontent.com/odysseusinc/DockerEnv/$LIBS_BRANCH/libs/libs_2.r -o libs/libs_2.r
curl https://raw.githubusercontent.com/odysseusinc/DockerEnv/$LIBS_BRANCH/libs/libs_3.r -o libs/libs_3.r
curl https://raw.githubusercontent.com/odysseusinc/DockerEnv/$LIBS_BRANCH/libs/libs_4.r -o libs/libs_4.r
curl https://raw.githubusercontent.com/odysseusinc/DockerEnv/$LIBS_BRANCH/libs/libs_5.r -o libs/libs_5.r
curl https://raw.githubusercontent.com/odysseusinc/DockerEnv/$LIBS_BRANCH/libs/libs_6.r -o libs/libs_6.r
curl https://raw.githubusercontent.com/odysseusinc/DockerEnv/$LIBS_BRANCH/libs/libs_7.r -o libs/libs_7.r

debootstrap --arch amd64 $DIST $BUILD_PATH http://archive.ubuntu.com/ubuntu/ # http://ubuntu.cs.utah.edu/ubuntu/
mount --bind /proc $BUILD_PATH/proc

cp $WS/install_packages.sh $BUILD_PATH/root/
cp -r $WS/libs $BUILD_PATH/root

# Strategus modules in the published runtime
mkdir "$BUILD_PATH/strategus_modules" || exit 1

#Impala drivers
mkdir $BUILD_PATH/impala/
cp $IMPALA_PATH/*.jar $BUILD_PATH/impala/

# BigQuery drivers
mkdir $BUILD_PATH/bigquery/
cp $BQ_PATH/*.jar $BUILD_PATH/bigquery/

# Netezza drivers
mkdir $BUILD_PATH/netezza/
cp $NETEZZA_PATH/*.jar $BUILD_PATH/netezza/

# Hive drivers
mkdir $BUILD_PATH/hive/
cp $HIVE_PATH/*.jar $BUILD_PATH/hive/

# Postgresql drivers
mkdir $BUILD_PATH/postgresql/
cp $POSTGRESQL_PATH/*.jar $BUILD_PATH/postgresql/

# Redshift drivers
mkdir $BUILD_PATH/redshift/
cp $REDSHIFT_PATH/*.jar $BUILD_PATH/redshift/

# Oracle drivers
mkdir $BUILD_PATH/oracle/
cp $ORACLE_PATH/*.jar $BUILD_PATH/oracle/

# Hive drivers
mkdir $BUILD_PATH/mssql/
cp $MSSQL_PATH/*.jar $BUILD_PATH/mssql/

# Snowflake drivers
mkdir $BUILD_PATH/snowflake/
cp $SNOWFLAKE_PATH/*.jar $BUILD_PATH/snowflake/

# Spark drivers
mkdir $BUILD_PATH/spark/
cp $SPARK_PATH/*.jar $BUILD_PATH/spark/

sudo chmod +x $BUILD_PATH/root/install_packages.sh
set -o pipefail
send_build_credentials | chroot "$BUILD_PATH" /root/install_packages.sh "$CRAN_DIST" "$CRAN_URL"

installer_status=$?
umount $BUILD_PATH/proc || exit 1
sudo rm -f $BUILD_PATH/root/install_packages.sh
sudo rm -fr $BUILD_PATH/root/libs
printf '%s\n' 'INSTANTIATED_MODULES_FOLDER=/strategus_modules' > "$BUILD_PATH/root/.Renviron" || exit 1
# To prevent unexpected package updates
sudo cp $WS/.Rprofile $BUILD_PATH/root/

if (( installer_status != 0 )); then
    echo "Runtime installation failed. Skipping archive creation." >&2
    exit "$installer_status"
fi

cd $BUILD_PATH || exit 1
tar czf $ARCHIVE .
echo "Distribution Archive built and available at $ARCHIVE"
