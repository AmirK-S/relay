# MasDrift's runtime plus a Java 21 JRE for Relay's refinement check. Python dependencies are pinned to the versions
# of the reconnaissance image (requirements.txt, from `pip freeze`). No torch: MasDrift's LLM-judge backend is not used.
FROM eclipse-temurin:21-jre AS jre

FROM python:3.12-slim
COPY requirements.txt /tmp/requirements.txt
RUN pip install --no-cache-dir -r /tmp/requirements.txt
COPY --from=jre /opt/java/openjdk /opt/java/openjdk
ENV JAVA_HOME=/opt/java/openjdk
ENV PATH=/opt/java/openjdk/bin:$PATH
WORKDIR /repo
