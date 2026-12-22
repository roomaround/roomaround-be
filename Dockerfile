FROM eclipse-temurin:25-jre-alpine@sha256:69c2a26e9894016e274c880fa542956d005b3755f84db765145185e87405bd89

ARG REVISION
ARG SCHEMA
ENV ROOMAROUND_REVISION=${REVISION}
LABEL org.opencontainers.image.revision=${REVISION}
LABEL org.roomaround.schema=${SCHEMA}
WORKDIR /app
COPY --chmod=0444 build/libs/roomaround.jar app.jar
USER 10001:10001
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
