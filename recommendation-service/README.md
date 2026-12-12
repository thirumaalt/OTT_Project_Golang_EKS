# recommendation-service

Builds the personalised shelves on the MyFlix home page. It combines a SQL recommendation engine with an optional AI layer: a local language model (served by Ollama) picks the best titles from a candidate list and explains each pick in one sentence.

- Language: Go (gin, GORM)
- Port: `8087`
- Database: the shared `myflix` Postgres database (read access to other services' tables)
- Reached through the API gateway at `/api/recommendation/*`

## What it does

| Shelf | Source | Needs |
| --- | --- | --- |
| Recently watched | Your last distinct plays | Play history |
| Because you watched X | Co-watch (people who watched X also watched Y) plus shared genre and tags | Play history |
| Trending now | Recent plays weighted by recency, plus likes and ratings | Nothing (used for new users) |
| Picked for you (AI) | Local LLM chooses 8 titles from a candidate pool and writes a reason for each | Play history and `LLM_BASE_URL` |

A user with no plays gets trending only. If the AI layer is off, slow or failing, the normal shelves are returned and nothing breaks.

## How the AI shelf works

```
Home page -> recommender -> database (history + candidates)
                              |
                       prompt builder  ->  local AI model (Ollama)
                                                 |
                                          answer checker -> cache (30 min) -> "Picked for you"
          fallback: the normal "Because you watched" shelf if the AI is slow or fails
```

1. Takes the user's last 8 distinct titles.
2. Builds up to 20 unwatched candidates: similar to the last three watches (co-watch and genre/tags), trending, then top-rated to fill the list.
3. Sends the model a prompt with the watched titles (labelled `r1`, `r2`, ...) and the candidates (by numeric id, with genre, themes and a short overview). The model returns JSON: `{"picks":[{"id":123,"because":"r1","reason":"..."}]}`.
4. Checks the answer:
   - ids that are not in the candidate list are dropped, duplicates removed;
   - a reason that names the recommended title itself is replaced with a data-based one ("Shares its crime and thriller feel with X, which you watched.");
   - a valid reason that names nothing watched gets the title the model chose attached ("..., like X.");
   - fewer than 3 valid picks means the AI result is discarded and the normal shelf is used.
5. Caches the result per user and watch state for 30 minutes. Only one generation runs at a time.
6. If the model has not answered within `AI_WAIT_SECONDS`, the request returns the normal shelf with `"pending": true`. Generation continues in the background, and the next request returns it from the cache.

The model can only choose from the candidate list, so it cannot invent titles. Watch history is sent only to the model at `LLM_BASE_URL`; use a local Ollama server to keep it inside your network.

## API

All paths are served at `/api/recommendation` (gateway) and need a JWT at the gateway.

| Method and path | Purpose |
| --- | --- |
| `GET /home?userId=<id>` | Rule-based shelves: `recent`, `because`, `trending` |
| `GET /ai/home?userId=<id>` | The AI shelf (`ai`), or the fallback shelf while pending or disabled |
| `GET /trending` | Trending titles |
| `GET /similar/:contentId` | Titles similar to one title |
| `POST /add`, `GET /get` | Legacy manual recommendations, kept for compatibility |
| `GET /actuator/health` | Health probe (service root, not under the prefix) |
| `GET /metrics` | Prometheus metrics (service root) |

`limit` (1 to 50) is accepted on the list endpoints.

### `/ai/home` response

```json
{
  "userId": 1,
  "source": "llm",
  "model": "qwen2.5:7b-instruct",
  "pending": false,
  "rows": [
    { "key": "ai", "title": "Picked for you",
      "items": [ { "id": 26, "title": "Shutter Island", "reason": "..." } ] }
  ]
}
```

| `source` | Meaning |
| --- | --- |
| `llm` | AI result (fresh or from cache) |
| `rules` | AI disabled, failed, or not ready; `rows` holds the normal shelf. `pending: true` means a generation is still running, so ask again shortly |
| `cold-start` | The user has no plays, so there is nothing to personalise |

## Configuration

| Variable | Default | Purpose |
| --- | --- | --- |
| `DATABASE_URL` | none (required) | Postgres connection string (from `myflix-database-secret`) |
| `PORT` | `8087` | Listen port |
| `LLM_BASE_URL` | empty (AI off) | OpenAI-compatible API root, for example `http://192.168.1.10:11434/v1` |
| `LLM_MODEL` | `qwen2.5:7b-instruct` | Model name as shown by `ollama list` |
| `LLM_TIMEOUT_SECONDS` | `120` | Maximum time for one model call |
| `AI_WAIT_SECONDS` | `25` | How long a request waits for the model before returning the fallback |
| `AI_CACHE_TTL_SECONDS` | `1800` | How long an AI result is reused |
| `AI_DEBUG` | `false` | Set to `true` to log the model's raw reply and each rejected reason (this puts watch titles in the logs, so turn it off afterwards) |

## Data it reads

`media`, `tags` (metadata-service), `watch_events` (watchhistory-service), `likes`, `ratings` (interaction-service). It owns only the legacy `recommendations` table. A column rename in an owning service breaks these queries without a compile error, so check this service when changing those tables.

## Running the AI model (Ollama)

On the machine with the GPU:

```powershell
ollama pull qwen2.5:7b-instruct
setx OLLAMA_HOST "0.0.0.0:11434"
setx OLLAMA_KEEP_ALIVE "30m"
```

Restart Ollama, then allow TCP 11434 through the firewall for your local network only. Set `LLM_BASE_URL` to `http://<that-machine-ip>:11434/v1`.

Model notes: `qwen2.5:7b-instruct` gives the best picks on a 6 GB GPU. `qwen2.5:3b-instruct` is faster but picks and explains less well. Models that print reasoning text before answering may not work with the JSON format. The first request after the model has been idle includes its load time, so it is slower.

## Build and deploy

```bash
docker build -t thiru98/myflix-recommendation-service:<new-tag> recommendation-service
docker push thiru98/myflix-recommendation-service:<new-tag>
kubectl -n myflix set image deployment/recommendation-service recommendation-service=thiru98/myflix-recommendation-service:<new-tag>
kubectl -n myflix rollout status deployment/recommendation-service
```

Use a new tag every time; a reused tag can serve a cached image. Roll back with `kubectl -n myflix rollout undo deployment/recommendation-service`. Environment variables live in `k8s/recommendation-service/deployment.yaml`. A rollout clears the in-memory cache.

## Test

Unit tests (no database or model needed):

```bash
go test ./...
```

Against the running service:

```bash
kubectl -n myflix port-forward svc/recommendation-service 8087:8087
curl "http://localhost:8087/api/recommendation/home?userId=1"
curl "http://localhost:8087/api/recommendation/ai/home?userId=1"
kubectl -n myflix logs deploy/recommendation-service | grep ai-recs
```

A good generation logs a line like `ai-recs: 8 picks, 1 reasons repaired, in 9.4s (model qwen2.5:7b-instruct)`. "Repaired" counts reasons the checker replaced; high numbers mean the model is not following the prompt well.

## Troubleshooting

| Symptom | Likely cause |
| --- | --- |
| `source: "rules"` and `pending: false` | `LLM_BASE_URL` is empty, the model is unreachable, or the reply was unusable (check the logs for `generation failed`) |
| `pending: true` | The model took longer than `AI_WAIT_SECONDS` (often a cold start); call again in about 15 seconds |
| `source: "cold-start"` | The user has no recorded plays |
| No AI shelf in the UI | The frontend only shows titles that match a file in the library; also hard-refresh (Ctrl+F5) after a frontend rollout |
| `ollama ps` shows nothing | The model unloaded after being idle, or the answer came from the cache |
| Cluster cannot reach Ollama | `OLLAMA_HOST` not `0.0.0.0`, firewall, or wrong IP; test with `kubectl -n myflix run llmtest --rm -it --image=curlimages/curl --restart=Never -- curl -s http://<ip>:11434/v1/models` |
| `traces export: ... zero addresses` in logs | Known: the tracing endpoint does not resolve; unrelated to recommendations |

## Known limits

- The cache is in memory and per pod, so it is cleared on restart and not shared between replicas. Run one replica, or add a shared cache first.
- Recommendations are per user, not per profile; all profiles on an account share one history.
- Quality depends on the model and on how much watch history exists. A small catalogue means the model sees most of what the user has not watched.
- Only one AI generation runs at a time, so many different users loading the page together will queue behind each other.

## Files

| File | Purpose |
| --- | --- |
| `main.go` | Service setup, routes, health and metrics, legacy endpoints |
| `engine.go` | SQL recommendation engine (co-watch, genre/tags, trending) and the `/home` handler |
| `ai.go` | AI layer: candidate pool, prompt, model call, answer checking, cache, `/ai/home` handler |
| `ai_test.go` | Unit tests for answer checking and the model call |
| `telemetry/` | Tracing and GORM instrumentation |
