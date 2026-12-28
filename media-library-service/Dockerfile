FROM golang:1.26 AS builder
WORKDIR /app
COPY . .
RUN CGO_ENABLED=0 GOOS=linux GOARCH=amd64 \
    GOFLAGS=-mod=mod go build -ldflags="-s -w" -o media-library-service .
# scratch has no /tmp, and Go buffers uploads over 32 MB in a temp folder.
RUN mkdir -m 1777 /upload-tmp

FROM scratch
# HTTPS certificates, needed when STORAGE_BACKEND is "s3".
COPY --from=builder /etc/ssl/certs/ca-certificates.crt /etc/ssl/certs/ca-certificates.crt
COPY --from=builder --chown=1000:1000 /upload-tmp /upload-tmp
COPY --from=builder /app/media-library-service /media-library-service
ENV TMPDIR=/upload-tmp
USER 1000:1000
EXPOSE 8001
ENTRYPOINT ["/media-library-service"]
