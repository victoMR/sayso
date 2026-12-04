# Imagen para la demo pública. Se construye desde esta carpeta, con el modelo de voz en models/speaker.onnx
# (git no lo versiona: si construyes desde un clon, descárgalo antes; ver README).
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
RUN mvn -q -B dependency:go-offline
COPY src ./src
# La imagen no se construye si una prueba falla. Para saltarlas en una urgencia:
#   docker build --build-arg SKIP_TESTS=true -t voz-pagos .
ARG SKIP_TESTS=false
RUN mvn -q -B -DskipTests=${SKIP_TESTS} package

# Debian/Ubuntu y no Alpine: ONNX Runtime necesita glibc.
FROM eclipse-temurin:21-jre
WORKDIR /app
RUN useradd --system --uid 10001 voz && mkdir -p /app/data /app/models && chown -R voz /app
COPY --from=build /src/target/voz-pagos-0.1.0-SNAPSHOT.jar app.jar
COPY models/speaker.onnx models/speaker.onnx
USER voz
# Las credenciales NO van en la imagen: PEY_API_KEY, PEY_WEBHOOK_SECRET, VOZPAGOS_ACCESS_CODE,
# VOZPAGOS_VOICE_KEY y GROQ_API_KEY se dan como variables de entorno al desplegar.
ENV SPRING_PROFILES_ACTIVE=public
EXPOSE 8080
# Libro, bitácora, bloqueos y huellas cifradas. Sin un disco montado aquí, se pierden al reiniciar.
VOLUME /app/data
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "app.jar"]
