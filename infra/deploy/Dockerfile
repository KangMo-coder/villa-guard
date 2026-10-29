FROM eclipse-temurin:21-jre
WORKDIR /app
ENV TZ=Asia/Seoul
ENV JAVA_OPTS="-Xms128m -Xmx512m"
COPY app.jar app.jar
EXPOSE 8080
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar app.jar"]
