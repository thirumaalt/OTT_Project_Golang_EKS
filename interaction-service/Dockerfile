FROM golang:1.26 AS builder
WORKDIR /app
COPY . .
RUN CGO_ENABLED=0 GOOS=linux GOARCH=amd64 \
    GOFLAGS=-mod=mod go build -ldflags="-s -w" -o interaction-service .

FROM scratch
COPY --from=builder /app/interaction-service /interaction-service
USER 1000:1000
EXPOSE 8089
ENTRYPOINT ["/interaction-service"]
