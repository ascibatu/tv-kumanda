# TV Kumanda (Android)

Android TV / Google TV için sade bir telefon kumandası.

- Ağdaki TV'yi kendisi bulur (mDNS, `_androidtvremote2._tcp`).
- Google'ın resmi "Android TV Remote v2" protokolünü kullanır (port 6466/6467). TV'de geliştirici modu veya ADB gerekmez.
- İlk açılışta TV ekranında çıkan 6 haneli kodla bir kez eşleşir, sonra doğrudan bağlanır.
- Üç sekme: **Kumanda** (yuvarlak yön tuşu, ses/kanal tuşları), **Kanallar** (0–9 tuş takımı ve düzenlenebilir kanal listesi), **Uygulamalar** (kısayollar ve ekran yansıtma).
- "Şu an" kartı: TV'de açık uygulamayı gösterir; kanal tuşlandığında listeden adını yazar ("2 · ATV").
  TV kanal bilgisini bildirmediği için kanal adı uygulamadan basılan tuşlara göre takip edilir.
- Hiçbir ek kütüphane kullanmaz (protobuf ve sertifika üretimi uygulamanın içinde).

## APK'yı alma

Bu depo GitHub'a yüklendiğinde **Actions** APK'yı otomatik derler:

- **Releases → "Son sürüm" → `tv-kumanda.apk`**: telefondan doğrudan indirip kurun.
- Ya da **Actions → son çalışma → Artifacts → tv-kumanda-apk**.

Telefonda kurarken "Bilinmeyen kaynaklardan yükleme" izni istenir; tarayıcınıza bu izni verin.

## Kullanım

1. TV açık, telefon aynı Wi-Fi'de olsun.
2. Uygulama TV'yi listeler, dokunun. Bulamazsa IP adresini elle yazın.
3. TV ekranında çıkan kodu girin. Bir daha sorulmaz.

## Düğmeleri değiştirme

Kanal listesi uygulama içinden düzenlenir (Kanallar → Düzenle). Uygulama kısayolları `Apps.java` içinde.
Uygulama düğmeleri paket adı (`com.netflix.ninja`) ya da bağlantı (`https://www.youtube.com`) alır.
Değişikliği GitHub'a gönderince yeni APK otomatik derlenir; aynı imzayla çıktığı için eskisinin üzerine kurulur.

## Yapı

```
app/src/main/java/com/batu/tvkumanda/
  MainActivity.java      ekranlar (TV bulma, eşleştirme, kumanda sekmeleri)
  DPadView.java          yuvarlak yön tuşu
  Channels.java          kanal listesi
  Apps.java              uygulama kısayolları ve isimleri
  Discovery.java         ağda TV arama (NsdManager)
  core/Proto.java        küçük protobuf kodlayıcı
  core/CertUtil.java     istemci sertifikası üretimi
  core/TvPairing.java    eşleştirme protokolü (6467)
  core/TvRemote.java     kumanda protokolü (6466)
```

Protokol, [androidtvremote2](https://github.com/tronikos/androidtvremote2) kütüphanesi örnek alınarak yazıldı.
