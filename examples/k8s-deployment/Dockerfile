FROM eclipse-temurin:17-jdk AS builder
RUN apt-get update && apt-get install -y --no-install-recommends cmake build-essential
WORKDIR /src
COPY core/ core/
COPY kotlin/ kotlin/
COPY examples/quickstart/ examples/quickstart/
RUN ./kotlin/gradlew -p examples/quickstart installDist --no-daemon && \
    mkdir /jni && cp kotlin/build/natives/linux-*/libtinywindow_jni.so /jni/

FROM gcr.io/distroless/java17-debian13:nonroot
COPY --from=builder /jni/ /app/jni/
COPY --from=builder /src/examples/quickstart/build/install/tinywindow-quickstart/lib/ /app/lib/
ENTRYPOINT ["java", "-Djava.library.path=/app/jni", "-cp", "/app/lib/*", "MainKt"]
