# Oturma Yeri — Android uygulaması

Colab not defterindeki (oturma_yeri_projesi_v2) sistemin telefonda çalışan hâli.
İnternet gerekmez: model (`app/src/main/assets/model.tflite`) telefonda çalışır.

## Ne yapar?
- Arka kamerayı açar, her karede sandalye / bank / kişi tespiti yapar (senin eğittiğin YOLO modeli).
- Colab'daki mantığın aynısı: boş/dolu (örtüşme ≥ 0.30 + kişi merkezi koltuğun içinde), yön (sol/ön/sağ üçte bir),
  mesafe (gerçek yükseklik × odak / kutu yüksekliği), aynı Türkçe cümleler.
- Mesaj 3 kare boyunca aynı kalırsa söylenir; yeni mesaj en erken 3 sn sonra, aynı mesaj 15 sn'de bir tekrarlanır.
- Ekranda kutular: kişi mavi, dolu yer kırmızı, boş yer yeşil.
- "Fotoğrafla test" düğmesi = Colab Hücre 6 (galeriden fotoğraf seç, sonucu göster ve seslendir).

## Colab'dan farkları (bilerek)
| Colab | Telefon | Neden |
|---|---|---|
| Görüntü aynalanıyordu (`cv2.flip`) | Aynalanmıyor | Dizüstü ön kamerası aynalıdır; telefonun arka kamerası değildir. Sol/sağ doğru çıkar. |
| Mesafe için sabit 65° görüş açısı | Kameranın kendi odak uzaklığı okunur (okunamazsa 65°) | Telefon kamerasına göre daha doğru mesafe. Fotoğraf testinde Colab gibi 65° kullanılır. |
| "Sesi aç" düğmesi | Gerek yok, ses otomatik açılır | Android'de tarayıcı kısıtlaması yok. |
| 10 dk süre sınırı | Sınır yok, "Durdur" düğmesi var | |

## APK nasıl üretilir?

### Yol 1 — GitHub ile (bilgisayara Android Studio kurmadan)
1. github.com'da yeni, boş bir depo oluştur (ör. `oturma-yeri-app`). Gizli (private) olabilir.
2. Bu klasörü VS Code'da aç, terminalde:
   ```
   git init
   git add .
   git commit -m "ilk sürüm"
   git branch -M main
   git remote add origin https://github.com/KULLANICI_ADIN/oturma-yeri-app.git
   git push -u origin main
   ```
   (Model 38 MB olduğu için GitHub web sitesine sürükle-bırak ile yükleme 25 MB sınırına takılır; git ile gönder.)
3. GitHub'da deponun **Actions** sekmesine gir. "APK Derle" işi ~5-8 dakikada biter.
4. Biten işe tıkla → en altta **Artifacts** → `OturmaYeri-apk` indir → zip'in içinde `app-debug.apk`.

### Yol 2 — Android Studio ile
1. Android Studio'yu kur, **Open** ile bu klasörü aç (Gradle senkronizasyonunu bekle).
2. **Build > Build App Bundle(s) / APK(s) > Build APK(s)**.
3. APK: `app/build/outputs/apk/debug/app-debug.apk`.
   Telefon USB ile bağlıysa ▶ (Run) düğmesi doğrudan kurar.

## Telefona kurulum
1. APK'yı telefona at (Drive, WhatsApp'ta kendine, USB…), dosyaya dokun.
2. "Bilinmeyen kaynaklardan yüklemeye izin ver" uyarısında izin ver.
3. Uygulamayı aç, kamera iznini ver.
4. Türkçe ses gelmiyorsa: Ayarlar > Erişilebilirlik (veya Sistem > Diller) > **Metin okuma çıkışı** →
   Google Konuşma Hizmetleri → Türkçe ses verisini yükle.

Android 8.0 ve üzeri gerekir.

## Ayarlar (kodda)
`app/src/main/java/com/oturmayeri/app/SeatLogic.kt` içindeki `SeatConfig`:
`CONF` (0.35), `OCC_T` (0.30), `FOV_DEG` (65), `SEAT_H` (sandalye 0.90 m, bank 0.85 m) — Colab'dakilerle aynı.

## Modeli değiştirmek
Colab Hücre 8 ile yeni bir `.tflite` üretirsen `app/src/main/assets/model.tflite` dosyasının yerine koy
(adı aynı kalsın) ve APK'yı yeniden derle. Uygulama hem NCHW hem NHWC girişli modelleri otomatik tanır.
Daha hızlı çalışsın istersen `yolo11n` modelini dışa aktarıp kullanabilirsin (daha küçük, ~3 kat hızlı).

## Dosyalar
- `SeatLogic.kt` — Colab Hücre 5 + Hücre 7 mantığı (tespit çözme, NMS, boş/dolu, yön, mesafe, mesaj, konuşma zamanlaması)
- `Detector.kt` — modeli yükler, letterbox + RGB/255 ön işleme, LiteRT ile çalıştırır
- `MainActivity.kt` — kamera, sesli komut, fotoğrafla test
- `OverlayView.kt` — kutuların çizimi
- `.github/workflows/apk.yml` — GitHub'da otomatik APK derleme
