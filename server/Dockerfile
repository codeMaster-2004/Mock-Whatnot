FROM gradle:8.10.2-jdk17 AS build
WORKDIR /src
COPY . .
RUN gradle installDist --no-daemon -q

FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /src/build/install/mini-whatnot-server /app
ENV PORT=8080 EVENT_LOG=/app/data/events.ndjson
EXPOSE 8080
CMD ["/app/bin/mini-whatnot-server"]
