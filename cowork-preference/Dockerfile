FROM eclipse-temurin:26.0.2.1_1-jdk-noble@sha256:9c0e8eddecccc0d5679b317b0c90fa7103ad25cae33df1c00280675eb681c7f8 AS builder
WORKDIR /workspace/cowork-preference

COPY --chmod=0755 cowork-preference/gradlew gradlew
COPY cowork-preference/gradle gradle
COPY cowork-preference/settings.gradle.kts cowork-preference/build.gradle.kts ./
RUN --mount=type=cache,id=cowork-gradle,target=/root/.gradle,sharing=locked \
    ./gradlew dependencies --configuration runtimeClasspath --no-daemon

COPY cowork-preference/src src
RUN --mount=type=cache,id=cowork-gradle,target=/root/.gradle,sharing=locked \
    ./gradlew installDist --no-daemon --build-cache

FROM builder AS verify
COPY .editorconfig /workspace/.editorconfig
RUN --mount=type=cache,id=cowork-gradle,target=/root/.gradle,sharing=locked \
    ./gradlew check --no-daemon --build-cache

FROM eclipse-temurin:26.0.2.1_1-jre-alpine-3.24@sha256:158186ab168dc35e5a8e799f6195eef61d57a86a73348fc3a1188317fc40f01c AS runtime
RUN addgroup -S -g 10001 app && adduser -S -u 10001 app -G app
WORKDIR /app
COPY --chown=app:app --from=builder /workspace/cowork-preference/build/install/cowork-preference/ ./
ENV JAVA_OPTS="-XX:+UseContainerSupport -XX:MaxRAMPercentage=75.0"
ENV PREFERENCE_LOG_DIR=/var/log/cowork/preference
RUN mkdir -p /var/log/cowork/preference && chown -R app:app /var/log/cowork
RUN test "$(stat -c %u /var/log/cowork)" = 10001
USER app
EXPOSE 9001
ENTRYPOINT ["/app/bin/cowork-preference"]
