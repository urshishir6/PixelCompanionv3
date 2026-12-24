# Database Schema & Migration Notes (v2 → v3)

`Db.kt` uses plain SQLite (`pixel.db`) with schema version bumped from **2 → 3**.
Existing user data (`memories`, `messages`, `reminders`, `notes`, `todos`, `custom`) is preserved untouched during upgrade via `CREATE TABLE IF NOT EXISTS`.

## New Tables Added in v3

### `daily_korean_words`
Tracks one TOPIK II Level 3 daily/workplace Korean vocabulary word per local calendar date (`yyyy-MM-dd`).

```sql
CREATE TABLE IF NOT EXISTS daily_korean_words(
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    word_date TEXT NOT NULL UNIQUE,
    word_kr TEXT NOT NULL,
    romanization TEXT NOT NULL,
    meaning_en_ne TEXT NOT NULL,
    example_kr TEXT NOT NULL,
    learned_at INTEGER NOT NULL,
    review_count INTEGER NOT NULL DEFAULT 0
);
```

- Automatically seeded once per day from `DailyKoreanCurriculum` (36 built-in practical words with English + Nepali meanings and example sentences).
- Optionally overridden by PC `/korean_word` when `PC_HYBRID` is connected.
- `review_count` increments whenever the user asks for today's Korean word (`"Korean word of today"`, `"today's Korean word"`, `"오늘의 한국어 단어"`, `"आजको कोरियन शब्द"`).

### `perception_logs`
Stores concise, privacy-first camera presence/lighting summaries (capped to the latest 200 rows; no images stored).

```sql
CREATE TABLE IF NOT EXISTS perception_logs(
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    event_type TEXT NOT NULL,
    summary TEXT NOT NULL,
    luminance REAL DEFAULT 0,
    motion_score REAL DEFAULT 0,
    ts INTEGER NOT NULL
);
```

### `link_logs`
Tracks hybrid backend transitions (`LOCAL_TABLET`, `PC_HYBRID`, `ESP32_BRIDGE`) and silent LLM fallback events (capped to the latest 200 rows).

```sql
CREATE TABLE IF NOT EXISTS link_logs(
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    backend_mode TEXT NOT NULL,
    event TEXT NOT NULL,
    detail TEXT DEFAULT '',
    ts INTEGER NOT NULL
);
```

## Export / Wipe Behavior
- `Db.exportJson()` now includes `daily_korean_words`, `perception_logs`, and `link_logs` alongside memories/notes/todos/reminders/custom commands.
- `Db.wipeAll()` clears all 9 tables.
- Pairing tokens remain stored separately in Android Keystore-backed `EncryptedSharedPreferences`.
