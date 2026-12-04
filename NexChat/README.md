# NexChat

Klien chat AI native Android (Kotlin + Jetpack Compose).

## Cara build
1. Buka folder ini di Android Studio (Koala 2024.1.1 atau lebih baru, JDK 17).
2. Tunggu Gradle sync selesai (Android Studio akan mengunduh Gradle 8.7 otomatis).
3. Build > Build APK(s), atau Run di HP.
   minSdk 28 (Android 9+).

## Cara pakai
1. Pengaturan > Tambah provider > pilih preset (OpenAI, OpenRouter, Claude, Gemini, Groq, ... atau Custom).
2. Tempel API key > "Ambil daftar model" > "Pilih model".
3. Di layar chat ada chip cepat: Web, File, Thinking, Token.

## Struktur
- data/Models.kt, Storage.kt : model data, penyimpanan terenkripsi + riwayat chat
- net/LlmClient.kt           : OpenAI-compatible + Anthropic (streaming, tools, daftar model)
- net/SearchClient.kt        : DuckDuckGo, Tavily, Brave, SerpApi, SearXNG, Google CSE (lama)
- net/FileTools.kt           : baca/tulis/edit file di dalam satu folder pilihan (SAF)
- ChatViewModel.kt           : loop agen (kirim > tool call > hasil > lanjut)
- ui/                        : layar chat, pengaturan, komponen
