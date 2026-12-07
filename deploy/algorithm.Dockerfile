FROM python:3.12-slim-bookworm
ARG DEBIAN_APT_MIRROR
ARG PYTHON_PACKAGE_INDEX=https://pypi.org/simple
ENV PYTHONUNBUFFERED=1 PYTHONDONTWRITEBYTECODE=1 YOLO_CONFIG_DIR=/var/lib/marinelens
RUN if [ -n "$DEBIAN_APT_MIRROR" ]; then \
      sed -i "s|http://deb.debian.org/|${DEBIAN_APT_MIRROR%/}/|g" /etc/apt/sources.list.d/debian.sources; \
    fi \
    && apt-get update \
    && apt-get install -y --no-install-recommends libgl1 libglib2.0-0 \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd -g 10002 marinelens \
    && useradd -r -u 10002 -g 10002 marinelens \
    && install -d -m 0750 -o 10002 -g 10002 /var/lib/marinelens
WORKDIR /app
COPY algorithm/requirements.txt ./requirements.txt
RUN pip install --no-cache-dir --no-deps --index-url https://download.pytorch.org/whl/cpu torch==2.6.0 torchvision==0.21.0 \
    && pip install --no-cache-dir --index-url "$PYTHON_PACKAGE_INDEX" --requirement requirements.txt
COPY algorithm/__init__.py algorithm/adapters.py algorithm/enhancement.py algorithm/registration.py algorithm/service.py ./algorithm/
COPY algorithm/wwe_uie ./algorithm/wwe_uie
USER 10002:10002
EXPOSE 8000
CMD ["python", "-m", "uvicorn", "algorithm.service:app", "--host", "0.0.0.0", "--port", "8000"]
