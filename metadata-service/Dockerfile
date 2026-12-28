FROM golang:1.26 AS builder
WORKDIR /app
COPY . .
RUN CGO_ENABLED=0 GOOS=linux GOARCH=amd64 \
    GOFLAGS=-mod=mod go build -ldflags="-s -w" -o metadata-service .

FROM scratch
# HTTPS certificates, needed for the calls to api.themoviedb.org.
COPY --from=builder /etc/ssl/certs/ca-certificates.crt /etc/ssl/certs/ca-certificates.crt
COPY --from=builder /app/metadata-service /metadata-service
USER 1000:1000
EXPOSE 8088
ENTRYPOINT ["/metadata-service"]