<div align="center">
  <img width="600" src="assets/branding/spotube_banner.png" alt="Spotube Logo">

[English](README.md) | **Türkçe**

Platformlar arası, genişletilebilir, açık kaynaklı bir müzik akışı platformu.<br>
Topluluğun veya senin geliştirdiğin eklentilerle kendi müzik meta verisi, çalma listesi ve ses
kaynağını getir. Merkeziyetsiz müzik akışı çağına doğru küçük bir adım!

<a href="https://spotube.org"><img alt="Web sitesini ziyaret et" height="56" src="https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/cozy/documentation/website_vector.svg"></a>
<a href="https://discord.gg/uJ94vxB6vg"><img alt="Discord Sunucusu" height="56" src="https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/cozy/social/discord-plural_vector.svg"></a>

<a href="https://patreon.com/krtirtho"><img alt="Patreon üzerinden destek ol" height="56" src="https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/cozy/donate/patreon-singular_vector.svg"></a>
<a href="https://www.buymeacoffee.com/krtirtho"><img alt="Bana bir kahve ısmarla" height="56" src="https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/cozy/donate/buymeacoffee-singular_vector.svg"></a>

[![HackerNews](https://hackerbadge.vercel.app/api?id=39066136&type=dark)](https://news.ycombinator.com/item?id=39066136)

<a href="https://opencollective.com/spotube"><img src="https://opencollective.com/spotube/donate/button.png?color=blue" alt="Open Collective üzerinden bağış yap" height="45"></a>

---

![Spotube Masaüstü](assets/feature-graphics/readme-hero.png)
![Spotube Mobil](assets/feature-graphics/readme-mobile.png)

****</div>

## 🌃 Özellikler

- 🧩 Eklenti destekli: Eklentiler aracılığıyla her platformu veya özel müzik hizmetini destekler.
- 🗺️ Popüler platformlar için topluluk eklentilerini kullan veya kendin geliştir.
- ⬇️ Parçaları **meta verileri** etiketlenmiş olarak özgürce indir.
- 🖥️ 📱 Platformlar arası destek.
- 🪶 Küçük boyut ve az veri kullanımı.
- 🕒 Eklenti desteğinden bağımsız, zamanla senkronize şarkı sözleri.
- ✋ Telemetri, tanılama verisi veya kullanıcı verisi toplanmaz.
- 🚀 Yerel (native) performans.
- 📖 Açık kaynaklı/özgür yazılım.
- 🔉 Çalma kontrolü sunucuda değil, cihazında yapılır.

### ⬇️ İndirme

Spotube'u resmî web sitesinden indir: https://spotube.org

### 🔄 Gecelik Sürümler

En güncel Spotube gecelik (nightly) sürümlerini
[resmî web sitesinden](https://spotube.org/downloads/nightly) edinebilirsin.

<details>
<summary>
<h3 style="display: inline;">🕳️ Kaynaktan derleme [Genişletmek için tıkla]</h3>
</summary>
<hr/>
<a href="https://github.com/team-spotube/spotube/actions"><img alt="GitHub iş akışı durumu" src="https://img.shields.io/github/actions/workflow/status/KRTirtho/spotube/spotube-release-binary.yml?+label=Build%20Status"></a>

Spotube bir Compose Multiplatform uygulamasıdır.

### 1. Ön koşullar

- Gradle'ı çalıştırmak için **JDK 21** (Gradle daemon JDK'sı ve GraalVM otomatik olarak sağlanır).
- [Gobley](https://gobley.dev) ile derlenen `composeApp` kitaplığı için **Rust** (`rustup` +
  `cargo`).
- **Android SDK**, yalnızca Android derlemeleri için.
- Henüz Maven Central'da bulunmayan
  **[ComposeNativeWebview](https://github.com/kdroidFilter/ComposeNativeWebview)**. Depoyu
  [
  `spotube-release-binary.yml`](.github/workflows/spotube-release-binary.yml) dosyasında
  `COMPOSE_WEBVIEW_COMMIT` olarak sabitlenen commit'te klonla ve içinde
  `./gradlew publishToMavenLocal` komutunu çalıştır.
- **Yalnızca Linux: VLC dahil çalışma zamanı kitaplıkları.** `:composeApp:run` dahil, uygulamayı
  çalıştırmak için gereklidir:

  | Dağıtım                  | Komut                                                                                                                                                                   |
  | ------------------------ | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
  | Debian/Ubuntu            | `sudo apt-get install libvlc5 vlc-plugin-base libwebkit2gtk-4.1-0 libgtk-3-0 libasound2 libgl1 libxtst6 libxi6 libxrender1`                                             |
  | Fedora                   | `sudo dnf install vlc-libs webkit2gtk4.1 gtk3 alsa-lib mesa-libGL libXtst libXi libXrender` (`vlc-libs` için [RPM Fusion](https://rpmfusion.org/Configuration) gerekir) |
  | Arch / CachyOS / Manjaro | `sudo pacman -S vlc webkit2gtk-4.1 gtk3 alsa-lib libglvnd libxtst libxi libxrender`                                                                                     |
  | openSUSE                 | `sudo zypper install libvlc5 libwebkit2gtk-4_1-0 libgtk-3-0 libasound2 Mesa-libGL1 libXtst6 libXi6 libXrender1`                                                         |

  Ubuntu 24.04+/Debian 13 üzerinde `libgtk-3-0` ve `libasound2` paketlerinin adları `libgtk-3-0t64`
  ve `libasound2t64` şeklindedir; apt bunu kendisi çözer.

### 2. Geliştirme modunda çalıştırma

Masaüstü (JVM), en hızlı düzenle/çalıştır döngüsü
```bash
./gradlew :composeApp:run
```

Android hata ayıklama (debug) APK'sı
```bash
./gradlew :composeApp:assembleStableDebug
```
> Gecelik kanal için `./gradlew :composeApp:assembleNightlyDebug` komutunu kullan.

Geliştirme derlemeleri hızlı kalır: Aşağıdaki yalnızca yayın sürümüne özgü iyileştirmeler atlanır.

### 3. Masaüstü uygulamasını derleme

Native derleme **yaklaşık 10 dakika** sürer, **tüm CPU çekirdeklerini** kullanır ve bellek
kullanımı en fazla **~15 GB RAM** olur. Yalnızca aşağıdaki görevlerde yapılır, `run` görevinde
hiçbir zaman yapılmaz.

**Native araç zinciri** (Nucleus ilk derlemede GraalVM CE'yi indirir; kendi kurulumunu kullanmak
için `GRAALVM_HOME` değişkenini ayarla):

| İşletim sistemi | Gereksinimler                                                                                                                                                                                                                                                             |
| --------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Linux           | `gcc`, `zlib` başlık dosyaları, `patchelf`; `.rpm` için `rpm`, `.AppImage` için `fuse` + `zstd`. <br/>Debian/Ubuntu: `sudo apt-get install build-essential zlib1g-dev patchelf rpm fuse zstd`. <br/>Fedora: `sudo dnf install gcc zlib-devel patchelf rpm-build fuse zstd` |
| macOS           | Xcode Command Line Tools (`xcode-select --install`)                                                                                                                                                                                                                       |
| Windows         | "Desktop development with C++" bileşeniyle Visual Studio Build Tools (`native-image` MSVC'yi bulamazsa "x64 Native Tools" komut istemini kullan)                                                                                                                           |

**Uygulama klasörünü derleyip çalıştırma:**

```bash
./gradlew :composeApp:createGraalvmNativeDistributable
```
> Çıktı klasörü: composeApp/build/compose/binaries/main/graalvm-app/

Tek adımda derleyip başlatma
```bash
./gradlew :composeApp:runGraalvmNativeDistributable
```

`spotube` ikili dosyasını birlikte derlendiği kitaplıkların yanında tut; bunları kendi
klasöründen yükler.

**Kurulum paketleri** (her işletim sistemi yalnızca kendi paketlerini derler):

| İşletim sistemi  | Komut                                                                   |
| ---------------- | ----------------------------------------------------------------------- |
| Linux            | `./gradlew :composeApp:packageGraalvmDeb :composeApp:packageGraalvmRpm` |
| Linux (AppImage) | `./gradlew :composeApp:packageGraalvmAppImage -PappImage=true`          |
| Windows          | `./gradlew :composeApp:packageGraalvmExe` (veya `packageGraalvmMsi`)    |
| macOS            | `./gradlew :composeApp:packageGraalvmDmg`                               |
> Çıktı klasörü: `composeApp/build/compose/binaries/main/graalvm-<format>`

> [!Tip]
> Gecelik kanal için (ayrı simgeler ve ad) `-Pnightly=true` ekle.

<details>
<summary>Linux AppImage paketi nasıl çalışır?</summary>

- [`DownloadLinuxGtkBundleTask`](buildSrc/src/main/kotlin/org/spotube/gradle/DownloadLinuxGtkBundleTask.kt),
  Ubuntu 24.04 paketlerini ([vlcj-bundler](https://github.com/team-spotube/vlcj-bundler-gradle-plugin)
  aracılığıyla yalnızca ses desteği olan VLC, GTK 3, WebKitGTK 4.1, glib-networking) indirir,
  yalnızca GTK/WebKit'in eriştiklerini tutar ve kitaplıkları `patchelf` ile yeniden konumlandırır.
  `ar`, `tar`, `zstd`, `readelf`, `patchelf` gerektirir.
- WebKitGTK'nın yardımcı süreç yolu derleme sırasında içine gömülür; bu nedenle
  [`AppImageEnvironment`](composeApp/src/jvmMain/kotlin/org/spotube/spotube/core/appimage/AppImageEnvironment.kt)
  başlangıçta bu yolu göreli bir yol olacak şekilde yamalar ve o dizine geçer. Ayrıca
  `GIO_EXTRA_MODULES` ile `WEBKIT_DISABLE_DMABUF_RENDERER=1` değişkenlerini ayarlar (paketteki
  WebKitGTK 2.44, ana sistemdeki daha yeni bir Mesa ile hiç çizim yapamaz).
- `main()` önce `GraalVmInitializer.initialize()` çağrısını yapmalıdır: VLC yükleyicisi ve ortam
  kurulumu `compose.application.resources.dir` değerini okur.

</details>

### 4. Native derleme bozuk, JVM çalışıyor

Native imaj kapalı bir dünyadır: Reflection, JNI veya JNA ile erişilen her şey (vlcj, Zipline,
NewPipe, ktor, datastore, ...) derleme sırasında bildirilmelidir. Nucleus bunların çoğunu üretir;
geri kalanı [`composeApp/graalvm/reachability-metadata.json`](composeApp/graalvm/reachability-metadata.json) dosyasındadır.

Belirtiler: `:composeApp:run` çalışırken native ikili dosyada `ClassNotFoundException`,
`NoSuchMethodException` veya `MissingReflectionRegistrationError` hatası alınır.

1. `./gradlew :composeApp:runWithNativeAgent` komutu, uygulamayı JVM üzerinde GraalVM'in izleme
   aracısıyla (tracing agent) başlatır.
2. Bozuk özelliği kullan, ardından **pencereyi normal şekilde kapat**. Ctrl+C kaydı siler.
3. `composeApp/graalvm/` içindeki güncellenen JSON dosyasını commit'le ve yeniden derle.

> [!Tip]
> `./gradlew :composeApp:runGraalvmNative` daha hızlı bir hata ayıklama döngüsüdür: Eksik kaydın
> adını bildiren hızlı bir `-Ob` derlemesi yapar.

> [!Warning]
> Elle yazılmış `uk.co.caprica.vlcj.binding.lib.LibVlc` girdisini koru; aksi halde çalma
> bileşeni başlatılamaz.

### 5. Üretim ve geliştirme derlemeleri

Üretim modu `package*`, `create*`, `notarize*` ve `nativeImageCompile` görevlerinde otomatik
olarak açılır. `-Pproduction=true|false` ile elle belirleyebilirsin.

| Alan                | Geliştirme                          | Üretim                                                                                                                          |
| ------------------- | ----------------------------------- | ------------------------------------------------------------------------------------------------------------------------------- |
| Rust kitaplığı      | hızlı `debug` profili               | LTO ve sembol temizleme (strip) ile `release` (31 MB → 1,8 MB)                                                                  |
| Masaüstü uygulaması | hot reload destekli JVM uygulaması  | boyut için iyileştirilmiş (`-Os`) GraalVM native imajı                                                                          |
| Native kitaplıklar  | tümü                                | yalnızca ana sistemin işletim sistemi/CPU'su; Skia `lib/` içinden yüklenir; Linux'ta JDK'nın 28 MB'lık kitaplığı yerine ~10 KB'lık `libjvm.so`/`libjava.so` ara katmanları (shim) |

Android, Rust profilini kendi derleme türüne göre seçer.

### 6. Yayınlama

[`spotube-release-binary.yml`](.github/workflows/spotube-release-binary.yml) iş akışını
`stable`, `beta` veya `nightly` seçeneğiyle elle (`workflow_dispatch`) çalıştır.

- **Beta:** Kararlı derlemenin `v<version>-beta.N` etiketli taslak hâli.
  `composeApp/build.gradle.kts` içindeki `betaNumber` değerini N yap; kararlı sürüm için tekrar
  `null` olarak ayarla.
- **Masaüstü:** Her platform (Linux x86_64 ve aarch64, Windows, Apple silicon ve Intel macOS)
  kurulum paketlerini kendi runner'ında derler.
- **Android:** İmzalı bir APK.

</details>
<hr/>


## 📚 Kaynaklar

**Temel teknolojiler**
- [Kotlin Multiplatform](https://kotlinlang.org/docs/multiplatform.html)
- [Compose Multiplatform](https://www.jetbrains.com/compose-multiplatform/)
- [Compose Hot Reload](https://github.com/JetBrains/compose-hot-reload)
- [Koin for KMP](https://insert-koin.io/docs/reference/koin-mp/kmp)
- [Ktor client](https://ktor.io/docs/client-create-multiplatform-application.html)
- [DataStore for KMP](https://developer.android.com/kotlin/multiplatform/datastore)

**Masaüstü ve native**
- [Nucleus](https://github.com/kdroidFilter/Nucleus): masaüstü paketleme ve GraalVM entegrasyonu
- [ComposeNativeWebview](https://github.com/kdroidFilter/ComposeNativeWebview)
- [GraalVM Native Image](https://www.graalvm.org/latest/reference-manual/native-image/) ve
  [erişilebilirlik meta verisi](https://www.graalvm.org/latest/reference-manual/native-image/metadata/)
- [Gobley](https://gobley.dev): Kotlin Multiplatform içinde Rust
- [vlcj](https://github.com/caprica/vlcj): ses çalma için VLC bağlamaları

**Eklentiler**
- [Zipline](https://github.com/cashapp/zipline): JS eklentilerini çalıştırır

## 👥 Spotube ekibi

- [Kingkor Roy Tirtho](https://github.com/team-spotube) - Kurucu, Proje Sorumlusu ve Baş Geliştirici
- [Owen Connor](https://github.com/owencz1998) - Havalı Discord Moderatörü
- [Piotr Rogowski](https://github.com/karniv00l) - macOS Geliştiricisi
- [Rusty Apple](https://github.com/RustyApple) - Gizemli Yabancı

## 💼 Lisans

Spotube açık kaynaklıdır ve [AGPL-3.0-or-later](/LICENSE) lisansıyla lisanslanmıştır.

<div align="center"><h4>© Copyright Spotube 2026</h4></div>
