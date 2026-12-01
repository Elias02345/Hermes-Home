FROM python:3.12-slim AS build
COPY requirements.txt .
RUN pip install --no-cache-dir --no-compile --target /deps -r requirements.txt \
 && find /deps -name "*.a" -delete && rm -rf /deps/bin /deps/numpy/tests

FROM python:3.12-slim
ARG APP_VERSION=dev
LABEL org.opencontainers.image.source=https://github.com/Elias02345/Hermes-Home \
      org.opencontainers.image.description="Hermes Home server: web UI for the displays and speech on the home network"
ENV PYTHONPATH=/deps PYTHONUNBUFFERED=1 PYTHONDONTWRITEBYTECODE=1 APP_VERSION=$APP_VERSION
COPY --from=build /deps /deps
WORKDIR /app
COPY main.py voice.py access.py models.json ./
COPY static ./static
EXPOSE 8657
# Long start period: the first start downloads about 850 MB of models.
HEALTHCHECK --interval=30s --timeout=5s --start-period=20m --retries=3 CMD ["python", "main.py", "health"]
STOPSIGNAL SIGTERM
CMD ["python", "main.py"]
