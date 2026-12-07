FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /build
COPY backend/pom.xml ./
COPY backend/src/main ./src/main
RUN mvn -B -ntp -DskipTests package

FROM eclipse-temurin:17-jre-jammy
ARG UBUNTU_APT_MIRROR
RUN if [ -n "$UBUNTU_APT_MIRROR" ]; then \
      sed -i "s|http://archive.ubuntu.com/ubuntu|${UBUNTU_APT_MIRROR%/}|g; s|http://security.ubuntu.com/ubuntu|${UBUNTU_APT_MIRROR%/}|g" /etc/apt/sources.list; \
    fi \
    && apt-get update \
    && apt-get install -y --no-install-recommends curl fontconfig fonts-noto-cjk \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd -g 10001 marinelens \
    && useradd -r -u 10001 -g 10001 marinelens \
    && install -d -m 0750 -o 10001 -g 10001 /storage
WORKDIR /app
COPY --from=build /build/target/marinelens-backend-0.1.0.jar ./marinelens.jar
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-Djava.awt.headless=true", "-Xms64m", "-Xmx384m", "-jar", "/app/marinelens.jar"]
