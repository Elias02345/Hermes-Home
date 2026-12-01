# Two images from one file: the default one for CPUs, and "--target cuda" for NVIDIA cards.
# CUDA 12 with cuDNN 9.10 on purpose: newer cuDNN versions dropped Pascal cards such as the GTX 1050 Ti.
FROM python:3.12-slim AS deps-cpu
COPY requirements.txt .
RUN pip install --no-cache-dir --no-compile --target /deps -r requirements.txt "sherpa-onnx==2.0.3"  && find /deps -name "*.a" -delete && rm -rf /deps/bin /deps/numpy/tests

FROM python:3.12-slim AS deps-cuda
COPY requirements.txt requirements-cuda.txt ./
RUN pip install --no-cache-dir --no-compile --target /deps -r requirements.txt  && pip install --no-cache-dir --no-compile --no-deps --require-hashes --target /deps -r requirements-cuda.txt  && find /deps -name "*.a" -delete && rm -rf /deps/bin /deps/numpy/tests /deps/sherpa_onnx*.data

FROM python:3.12-slim AS base
ARG APP_VERSION=dev
LABEL org.opencontainers.image.source=https://github.com/Elias02345/Hermes-Home       org.opencontainers.image.description="Hermes Home server: control center, speech and the link between displays and Hermes"
ENV PYTHONPATH=/deps PYTHONUNBUFFERED=1 PYTHONDONTWRITEBYTECODE=1 APP_VERSION=$APP_VERSION
WORKDIR /app
COPY main.py voice.py access.py updates.py homeassistant.py models.json models-gpu.json ./
COPY static ./static
EXPOSE 8657
# Long start period: the first start downloads the models.
HEALTHCHECK --interval=30s --timeout=5s --start-period=30m --retries=3 CMD ["python", "main.py", "health"]
STOPSIGNAL SIGTERM
CMD ["python", "main.py"]

FROM base AS cuda
# The CUDA build of sherpa-onnx links the sound library even though nothing is played here.
RUN apt-get update -qq && apt-get install -y -qq --no-install-recommends libasound2t64 >/dev/null && rm -rf /var/lib/apt/lists/*
COPY --from=deps-cuda /deps /deps
# Everything but the driver itself (libcuda) must be there, or the card would silently not be used.
RUN ! LD_LIBRARY_PATH=/deps/nvidia/cublas/lib:/deps/nvidia/curand/lib:/deps/nvidia/cuda_runtime/lib ldd /deps/sherpa_onnx/lib/libonnxruntime_providers_cuda.so | grep 'not found' | grep -v libcuda.so
ENV NVIDIA_VISIBLE_DEVICES=all NVIDIA_DRIVER_CAPABILITIES=compute,utility     LD_LIBRARY_PATH=/deps/nvidia/cublas/lib:/deps/nvidia/curand/lib:/deps/nvidia/cudnn/lib:/deps/nvidia/cufft/lib:/deps/nvidia/cu12/lib:/deps/nvidia/cuda_runtime/lib

FROM base AS cpu
COPY --from=deps-cpu /deps /deps
