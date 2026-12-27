# ---- build stage: Python packages (cached by Kaniko) ----
FROM ubuntu:24.04 AS build

RUN apt-get update && apt-get install -y --no-install-recommends python3-venv ca-certificates \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app
COPY requirements.txt .
RUN python3 -m venv /opt/venv \
    && /opt/venv/bin/pip install --no-cache-dir -r requirements.txt \
    && /opt/venv/bin/pip uninstall -y pip

# ---- final stage: only what the service needs to run ----
FROM ubuntu:24.04

ENV PYTHONUNBUFFERED=1 \
    PATH=/opt/venv/bin:$PATH

# Jenkins passes the build number here, so Kaniko never reuses an old cached upgrade layer.
ARG APT_REFRESH=local
RUN echo "apt refresh: ${APT_REFRESH}" \
    && apt-get update && apt-get upgrade -y \
    && apt-get install -y --no-install-recommends python3 ca-certificates ffmpeg \
    && rm -rf /var/lib/apt/lists/* \
    && userdel -r ubuntu \
    && useradd --create-home --uid 1000 appuser

COPY --from=build /opt/venv /opt/venv

WORKDIR /app
COPY *.py ./

USER appuser

EXPOSE 8092
CMD ["uvicorn", "main:app", "--host", "0.0.0.0", "--port", "8092"]