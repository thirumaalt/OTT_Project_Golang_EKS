FROM golang:1.26 AS builder
WORKDIR /app
COPY . .
RUN CGO_ENABLED=0 GOOS=linux GOARCH=amd64 \
    GOFLAGS=-mod=mod go build -ldflags="-s -w" -o user-service .

FROM scratch
COPY --from=builder /app/user-service /user-service
USER 1000:1000
EXPOSE 8085
ENTRYPOINT ["/user-service"]
