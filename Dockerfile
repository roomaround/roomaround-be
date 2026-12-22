FROM eclipse-temurin:21-jre-alpine@sha256:5d7689f47d670aca766b9503a70bccc2d73b4eb9221ae8f714ae958313c4ce70

ARG REVISION
ARG SCHEMA
ENV ROOMAROUND_REVISION=${REVISION}
LABEL org.opencontainers.image.revision=${REVISION}
LABEL org.roomaround.schema=${SCHEMA}
WORKDIR /app
COPY --chmod=0444 build/libs/roomaround.jar app.jar
USER 10001:10001
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
