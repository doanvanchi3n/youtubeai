# youtubeai

Analytics for YouTube channels, with sentiment analysis of Vietnamese comments. Paste a channel URL and the app pulls its videos and comments from the YouTube Data API, stores them in MySQL, and shows growth, engagement and comment sentiment on a dashboard.

Personal project. The user interface and most of the documents in this repository are in Vietnamese.

## Architecture

```mermaid
flowchart TD
    UI[React dashboard] <--> API[Spring Boot REST API]
    API -->|creates job| DB[(MySQL)]
    Worker[Job worker<br/>polls every 3 s] <--> DB
    Nightly[Nightly sync<br/>03:30] --> DB
    Worker --> YT[YouTube Data API v3]
    Nightly --> YT
    Batch[Comment batch<br/>50 per minute] <--> DB
    Batch <--> AI[Flask AI module<br/>PhoBERT or scikit-learn]
```

- **Ingestion.** `YouTubeApiService` handles pagination, requests videos 50 ids at a time, and skips videos with comments turned off.
- **Background jobs.** Analysing a channel creates a job with a status and an error message, so the UI can poll instead of waiting on a long request.
- **Storage.** Videos and comments are upserted by their YouTube ids. Each sync adds a row per video to `video_stats_history` and one row per channel per day to `analytics`.
- **Sentiment.** A scheduled task sends unanalysed comments to the AI module in batches of 50.

## Dataset and training

`ai_module/app/scripts/preprocess_training_data.py` merges five public Vietnamese datasets into one training set:

| Task | Sources |
| --- | --- |
| Sentiment | VLSP 2016, AIVIVN 2019, Synthetic Vietnamese Students' Feedback |
| Emotion | UIT-VSMEC, ViGoEmotions |

| Step | Sentiment | Emotion | Total |
| --- | --- | --- | --- |
| Merged, after noise filtering | 31,957 | 27,363 | 59,320 |
| Exact and near duplicates removed | 753 | 4,844 | 5,597 |
| Training rows leaking into validation or test removed | 252 | 2,243 | 2,495 |
| Final | 30,952 | 20,276 | 51,228 |

Counts come from [`preprocessing_report.json`](ai_module/data/processed/preprocessing_report.json). The training split is then oversampled to balance the classes. The CSV files themselves are not in Git.

The cleaned data was uploaded to Kaggle, where two `vinai/phobert-base` models were fine-tuned on a T4 GPU with early stopping on validation macro F1. The three notebook cells are in the repository: [check the data](ai_module/kaggle_cell1_check_dataset.py), [train](ai_module/kaggle_cell2_train_phobert.py), [plot the results](ai_module/kaggle_cell3_plot_training_status.py).

Test-set results recorded in the [training report](ai_module/BAO_CAO_CONG_VIEC_PHOBERT_27_05_2026.md) (Vietnamese):

| Task | Classes | Accuracy | Macro F1 |
| --- | --- | --- | --- |
| Sentiment | 3 | 0.85 | 0.79 |
| Emotion | 5 | 0.67 | 0.58 |

These numbers come from public datasets, not from real YouTube comments. The app also adjusts predictions with keyword rules, so they describe the model rather than the whole system.

## Run locally

Requires Java 17, Python 3.12, Node.js 22 and MySQL 8.

```bash
# 1. Database
mysql -u root -p -e "CREATE DATABASE youtubeai"
mysql -u root -p youtubeai < database/schema.sql

# 2. Backend, http://localhost:8080
export YOUTUBE_API_KEY=...            # your own key
export SPRING_DATASOURCE_PASSWORD=...
export JWT_SECRET=...                 # at least 64 characters
cd backend && ./mvnw spring-boot:run

# 3. AI module, http://localhost:5000
cd ai_module && pip install -r requirements.txt && python main.py

# 4. Frontend, http://localhost:5173
cd frontend && npm install && npm run dev
```

Environment variables take precedence over `application.properties`. The PhoBERT weights are too large for Git; without them the module looks for scikit-learn models, and if there are none it returns a neutral default.

The helper endpoints under `/api/dev` exist only when the backend runs with `SPRING_PROFILES_ACTIVE=dev`.

## Tests

```bash
cd backend && ./mvnw test              # in-memory H2, no MySQL needed
cd ai_module && python -m pytest tests # no model weights needed
```

CI also loads `database/schema.sql` into MySQL 8 and builds the frontend.

## A bug worth explaining

The first version of the sync deleted a channel's videos and inserted them again. It looked correct, because the dashboard always showed fresh totals. But every run also deleted the per-video history, and the nightly run removed all comments and their sentiment without fetching them again. The sync now upserts by YouTube id, and `YouTubeAnalysisServiceSyncTest` covers repeated runs.

## Known limitations

- Each sync reloads the whole channel. There is no incremental loading and no copy of the raw API responses.
- There is no retry or backoff when the YouTube API fails or the quota runs out.
- Videos removed from YouTube keep their last known numbers and still count towards channel totals.
- The admin area contains placeholder features, such as backup, support tickets and sensitive keywords.
