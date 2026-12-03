FROM eclipse-temurin:25-jre-jammy
LABEL maintainer="Odysseus Data Services, Inc: support@odysseusinc.com"
VOLUME /tmp
VOLUME /libs-r
RUN apt-get update && apt-get upgrade -y \
    && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends sudo \
    && rm -rf /var/lib/apt/lists/*
RUN ln -fs /usr/share/zoneinfo/Etc/GMT /etc/localtime && dpkg-reconfigure -f noninteractive tzdata
ENV R_INSTALL_SCRIPT=libs.r
ADD execution-engine-exec.jar /execution-engine.jar
RUN mkdir /runtimes
COPY descriptor_base.json /runtimes/descriptor_base.json
RUN ls -la /runtimes/*
EXPOSE 8888
CMD ["java", "--add-opens", "java.base/java.nio=ALL-UNNAMED", "--add-opens", "java.base/java.net=ALL-UNNAMED", "-Djava.security.egd=file:/dev/./urandom", "-jar", "/execution-engine.jar"]
