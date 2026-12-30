# Repo Captain — CloudStream Extensions

Repositori ekstensi CloudStream untuk **Muse Indonesia** (YouTube).

## Cara Memasang di CloudStream

Tambahkan URL repositori berikut di **Pengaturan → Ekstensi → Tambah Repositori**:

```text
https://raw.githubusercontent.com/rioperoooo/cs-repo/master/repo.json
```

## Plugin

- **MuseIndonesiaProvider** — Menampilkan video terbaru dan playlist resmi dari channel YouTube [@museindonesia](https://www.youtube.com/@museindonesia).

## Build Manual (Lokal)

```bash
./gradlew MuseIndonesiaProvider:make makePluginsJson
```

Hasil build akan tersedia di:
- `MuseIndonesiaProvider/build/MuseIndonesiaProvider.cs3`
- `build/plugins.json`

## Build Otomatis (GitHub Actions)

Workflow `.github/workflows/build.yml` otomatis membuild plugin dan mengirim hasilnya ke branch `builds` (`plugins.json` dan `*.cs3`) setiap kali ada push ke `master`/`main` atau dijalankan manual lewat tab **Actions → Build → Run workflow**.
