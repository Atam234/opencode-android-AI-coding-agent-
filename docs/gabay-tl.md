# Gabay sa Augop.47

Para sa pag-setup, pagpapalit at pag-ayos ng app at server nang mag-isa.

> **Public ang repo na ito.** Huwag ilagay dito ang password, API key o address ng server mo.
> Sa gabay na ito, palitan ang `PASSWORD_MO` at `CODESPACE_MO` ng sarili mo.

## Laman

1. [Paano gumagana](#1-paano-gumagana)
2. [Araw-araw na gamit](#2-araw-araw-na-gamit)
3. [Unang setup ng server](#3-unang-setup-ng-server)
4. [Pag-troubleshoot](#4-pag-troubleshoot)
5. [Mga config na puwedeng palitan](#5-mga-config-na-puwedeng-palitan)
6. [Ano ang binago sa app](#6-ano-ang-binago-sa-app)
7. [Pagpapalit sa app](#7-pagpapalit-sa-app)
8. [Pag-build ng sariling APK](#8-pag-build-ng-sariling-apk)
9. [Mga salitang dapat malaman](#9-mga-salitang-dapat-malaman)

## 1. Paano gumagana

```
Augop.47 (cellphone) ──┐
                       ├─► address ng GitHub ─► port 4096 ─► opencode serve ─► AI model
Chrome ────────────────┘                        └────── nasa loob ng Codespace ──────┘
```

Lima ang kailangang sabay na gumagana. Kapag may sira, isa sa mga ito ang dahilan:

| # | Bahagi | Paano malalamang ayos |
| --- | --- | --- |
| 1 | Codespace | Bukas ito sa github.com/codespaces |
| 2 | `opencode serve` | May `server listening` sa Terminal |
| 3 | Port `4096` | Nasa **Ports** tab at **Public** |
| 4 | Address, username, password | Tugma ang nasa app sa nasa Terminal |
| 5 | AI model | Sumasagot ang AI sa chat |

Nasa Codespace ang mga file, chat at API key. Screen lang ang cellphone.

## 2. Araw-araw na gamit

1. Buksan ang Codespace mula sa github.com/codespaces.
2. Sa Terminal: `bash ~/start.sh`
3. Hintayin ang `server listening`, tapos `PUBLIC NA`.
4. Sa Augop.47, pindutin ang **Retry**.
5. Kapag tapos na: github.com/codespaces → **⋯** → **Stop codespace**.

Huwag patakbuhin ang `start.sh` habang may ginagawa ang AI. Nire-restart nito ang server.

### Awtomatikong bukas at sara

Kapag nakaayos ito, bubuksan ng app ang Codespace pagbukas mo ng Augop.47, at ihihinto ito mga
5 minuto pagkasara mo. Hindi ito hihinto habang may ginagawa ang AI.

1. **Gumawa ng GitHub token:** github.com/settings/tokens/new (**classic**). Lagyan ng check ang
   **codespace** lang, pumili ng expiration, tapos **Generate token**. Kopyahin ito.
2. **Sa Terminal ng Codespace**, sa loob ng folder ng proyekto mo, kapag walang ginagawa ang AI:

   ```sh
   curl -fsSL https://raw.githubusercontent.com/Atam234/opencode-android-AI-coding-agent-/claude/blissful-maxwell-rhijur/scripts/codespace-auto.sh -o /tmp/auto.sh
   bash /tmp/auto.sh
   ```

   Itatanong nito ang password ng server (ilagay ang ginagamit na ng app) at ang token.
3. **Basahin ang resulta.** Susubukan ng script ang server mula sa labas. Kapag lumabas ang
   `GUMAGANA NA ANG SERVER`, ire-rebuild nito ang Codespace para kusa nang umandar sa susunod. Kapag
   `HINDI PA GUMAGANA`, nasa ibaba nito ang dahilan. Kung sabihin nitong hindi na-rebuild:
   Command Palette → **Codespaces: Rebuild Container**.
4. **Sa app:** **Settings → Start Automatically** → i-paste ang parehong token → **Save**.

Nasa `/workspaces/.augop` ang password, token, chat at log, kaya hindi nabubura sa rebuild. Mabubura
naman ang mga program na in-install mo sa labas ng `/workspaces`.

| Kapag may problema | Gawin |
| --- | --- |
| **Off** ang Start Automatically | Wala pang token sa app. Gawin ang hakbang 4 |
| `Shutdown` o `Starting` | Binubuksan pa ng app ang Codespace. Maghintay |
| `GitHub · HTTP 401` | Mali o expired ang token |
| `GitHub · HTTP 402` | Malamang ubos na ang libreng oras ngayong buwan |
| `GitHub · HTTP 403` o `404` | Walang check ang **codespace**, o ibang GitHub account ang gumawa ng token |
| `Available · HTTP 302` | Bukas ang server pero Private ang port |
| `Available · HTTP 404` o `502` | Bukas ang Codespace pero hindi umandar ang OpenCode. Ulitin ang hakbang 2 at 3 |
| HTTP 401 sa **Save** | Mali o expired ang token |
| HTTP 403 o 404 sa **Save** | Walang check ang **codespace**, o ibang GitHub account ang gumawa ng token |
| Bumukas ang Codespace pero hindi kumonekta ang app | `cat /workspaces/.augop/server.log` |
| Walang `server.log` | Hindi pa na-rebuild ang Codespace |
| Gusto itong patayin | **Settings → Start Automatically → Remove** |

Kasinghalaga ng password ang token: kaya nitong magbukas at gumamit ng mga Codespace mo. Huwag itong
ipakita sa iba o ilagay sa GitHub. Kapag lumabas ito, burahin sa github.com/settings/tokens.

### Pumili ng GitHub repo sa app

Kapag nakaayos na ang nasa itaas, puwede kang magtrabaho sa kahit anong repo mo:

1. **Isang beses lang:** github.com/settings/tokens → pindutin ang token mo → lagyan din ng check ang
   **repo** → **Update token**. Hindi magbabago ang token, kaya wala kang papalitan sa app o Codespace.
2. Gumawa ng bagong chat → **All Projects** → **GitHub Repositories** → piliin ang repo.
3. Iko-clone ito sa `/workspaces/pangalan-ng-repo`, at doon magsisimula ang chat.
4. Kapag tapos na ang gawa, sabihin sa AI: *“I-commit at i-push mo sa bagong branch.”*

| Kapag may problema | Gawin |
| --- | --- |
| Public na repo lang ang nakikita | Walang check ang **repo** sa token |
| `Authentication failed` o `Repository not found` | Walang **repo** ang token, o hindi pa napapatakbo ang `auto.sh` sa Codespace |
| Hindi makagawa ng pull request ang AI | Patakbuhin ulit ang `auto.sh` (hakbang 2 sa itaas), tapos i-stop at buksan ang Codespace |
| Matagal ang clone | Malaki ang repo. Hanggang 10 minuto ang hihintayin ng app |

Mas malakas ang token na may **repo**: kaya nitong basahin at baguhin ang lahat ng repo mo, pati private.

### Modal: GPU para sa AI video at larawan

Nagpapaupa ang [Modal](https://modal.com) ng GPU bawat segundo. Sa chat ng app, ipadala ito:

```
Patakbuhin ang command na ito at ibigay sa akin ang buong link at code na lalabas:
curl -fsSL https://raw.githubusercontent.com/Atam234/opencode-android-AI-coding-agent-/claude/blissful-maxwell-rhijur/scripts/codespace-modal.sh -o /tmp/modal.sh && bash /tmp/modal.sh
```

Buksan ang link, mag-sign in, tapos ipadala: *“Patakbuhin ulit ang /tmp/modal.sh”*. Dapat lumabas ang
`NAKAKABIT NA ANG MODAL`. Nasa `/workspaces/.augop/modal` ang login, at nasa `~/.config/opencode/AGENTS.md`
ang bilin sa AI na magpaalam muna bago gumastos.

Gastos at limit: modal.com/settings → **Usage and billing**.

### Offline AI: AI sa mismong cellphone

Gumagana ito kahit walang internet at walang server.

1. **Settings → Offline AI** (o **Use Offline AI** sa unang screen).
2. Pindutin ang **Download** ng model. Gumamit ng Wi-Fi: isang beses lang ito, tapos offline na.
3. Pindutin ang **Chat** at magtanong.

| Model | Laki | Para saan |
| --- | --- | --- |
| Qwen2.5 Coder 0.5B | mga 430 MB | Pinakamabilis. Maiikling code |
| Qwen2.5 Coder 1.5B | mga 1.1 GB | Mas magaling, pero mga tatlong beses na mas mabagal |

**Kung may na-download ka nang model:** pindutin ang **Add a Model From Files** at piliin ang `.gguf` sa file manager.
Hindi ito kinokopya, kaya huwag ilipat o burahin ang file. **Remove** ay nag-aalis lang sa listahan.

- Dapat **GGUF** at pang-chat (may `Instruct` o `Chat` sa pangalan).
- Para sa 4 GB na RAM: hanggang mga **1 GB** na file. Piliin ang `Q4_0` o `Q4_K_M`.
- Hindi gagana ang `.safetensors`, `.bin`, MNN o MLC.

**Para bumilis:** maikli at tiyak na tanong, **New Chat** kapag bagong paksa, isara ang ibang app, at huwag hayaang
uminit ang cellphone. Mas tama ang sagot kapag English ang tanong.

**Para gumawa ito sa server mo (GitHub Codespace):**

1. Sa chat ng project, pindutin ang pangalan ng model → **This Phone → Offline AI**. O sa Offline AI, pindutin ang
   **Choose a Project to Work In** → pumili ng project o **GitHub Repositories**.
2. Magbigay ng isang maliit na utos, halimbawa: *“Make a Python script fib.py that prints the first 10 Fibonacci numbers, then run it.”*
3. Basahin ang gagawin nito, tapos **Allow Once** o **Always Allow**.

Nasa cellphone ang AI, pero sa Codespace ang files at commands, kaya kailangan ng internet dito. Gamitin ang **1.5B**.

**Hindi nito kaya:** gumawa ng buong app o mag-ayos ng mahirap na bug. Online na model ang para doon.

| Kapag may problema | Gawin |
| --- | --- |
| `Not enough storage` | Magbura ng files hanggang may sapat na bakante |
| `Couldn’t download the model` | Tingnan ang internet, tapos pindutin ulit ang **Download** |
| `Couldn’t load the model` | Isara ang ibang app, o gamitin ang 0.5B |
| `This isn’t a GGUF model` | Mali ang uri ng file. Mag-download ng `.gguf` |
| `Couldn’t find the file` | Nailipat o nabura ang file. **Remove**, tapos idagdag ulit |
| `Stopped because the model kept repeating itself` | Paikliin ang utos, mag-English, o gamitin ang 1.5B |
| `This message is too long` | Hatiin ang tanong o code |

## 3. Unang setup ng server

Sa Terminal ng Codespace:

```sh
npm install -g @opencode/cli
opencode --version
```

Dapat 2.6 o mas bago. Gumawa ng password:

```sh
openssl rand -hex 12
```

Gawin ang `start.sh`. Palitan ang `PASSWORD_MO` at ang pangalan ng folder:

```sh
cat > ~/start.sh <<'EOF'
pkill opencode
sleep 1
cd /workspaces/PANGALAN_NG_REPO
export OPENCODE_PASSWORD='PASSWORD_MO'
opencode serve --hostname 0.0.0.0 --port 4096 &
for i in 1 2 3 4 5 6; do
  sleep 5
  gh codespace ports visibility 4096:public -c "$CODESPACE_NAME" && echo "PUBLIC NA" && break
done
wait
EOF
bash ~/start.sh
```

Ang bawat linya:

| Linya | Ginagawa |
| --- | --- |
| `pkill opencode` | Hinihinto ang lumang server para hindi mag-agawan sa port |
| `cd ...` | Dito magtatrabaho ang AI |
| `export OPENCODE_PASSWORD=...` | Password ng server |
| `--hostname 0.0.0.0` | Tumatanggap ng koneksiyon mula sa labas ng Codespace |
| `--port 4096` | Numero ng port. Kasama ito sa address |
| `&` at `wait` | Pinatatakbo ang server habang ginagawang Public ang port |

Para makita ang address:

```sh
echo "https://$CODESPACE_NAME-4096.app.github.dev"
```

Sa app: **Add Server Manually**, tapos ang address, username na `opencode`, at ang password.

**Mga package na hindi gagana sa app:** `opencode-ai` (version 1) at `@opencode-ai/cli` (lumang
beta). Wala silang `/api/info` na hinahanap ng app.

## 4. Pag-troubleshoot

### Sundan ang pagkakasunod na ito

Sa Terminal ng Codespace, magbukas ng bagong tab gamit ang **+**:

```sh
curl -s -o /dev/null -w '%{http_code}\n' -u opencode:PASSWORD_MO http://127.0.0.1:4096/api/info
```

| Lumabas | Ibig sabihin | Susunod |
| --- | --- | --- |
| `200` | Ayos ang server at password | Nasa port ang problema. I-check ang **Ports** |
| `401` | Mali ang password | Tingnan ang nasa `~/start.sh`: `cat ~/start.sh` |
| `404` | Maling version ng OpenCode | Ulitin ang [setup](#3-unang-setup-ng-server) |
| `000` | Hindi tumatakbo ang server | `bash ~/start.sh` |

Kapag `200` na, buksan ang address sa **Incognito** ng Chrome. Ganoon ang tingin ng app, dahil hindi
ito naka-login sa GitHub.

- Lumabas ang OpenCode: ayos ang port.
- Lumabas ang GitHub login: Private pa ang port.

### Ayon sa mensahe sa app

| Mensahe | Dahilan | Ayos |
| --- | --- | --- |
| HTTP 302 | Private ang port | **Ports** → pindutin nang matagal ang `4096` → **Port Visibility → Public** |
| HTTP 404 | Nakahinto ang Codespace, wala ang port, o lumang version ng OpenCode | Buksan ang Codespace, `bash ~/start.sh`, i-check ang `opencode --version` |
| HTTP 502 | Bukas ang Codespace pero hindi tumatakbo ang server | `bash ~/start.sh` |
| “The server rejected these credentials.” | Mali ang username o password | I-edit ang server sa app |
| Offline | Hindi maabot ang server | Pindutin ang **Retry**. Kung ayaw, buksan ang address sa Incognito para makita ang code |

### Iba pang problema

| Problema | Dahilan | Ayos |
| --- | --- | --- |
| “There was a problem parsing the package” | Mas mataas na Android ang hinihingi ng APK, o putol ang download | Gamitin ang APK na may `MIN_SDK = 30`. I-download ulit |
| “App not installed” | Iba ang signing key ng bagong APK | I-uninstall ang luma. Mawawala ang naka-save na server sa app, pero hindi ang chat |
| Kusang humihinto ang server | 30 minutong walang galaw sa Codespace. Hindi binibilang ng GitHub ang gamit mula sa app | Kapag naka-on ang **Start Automatically**, pinananatiling gising ng app ang Codespace habang may ginagawa ang AI (hanggang 4 na oras), at binubuksan ulit kapag huminto. Tingnan ang `~/.augop-awake.log` sa Codespace |
| `address already in use` | May naunang server pa | `pkill opencode`, tapos ulitin |
| `opencode: command not found` | Hindi naka-install | `npm install -g @opencode/cli` |
| Walang dictation o Language sa Settings | Kailangan ng Android 13 | Normal sa Android 11 at 12 |
| Walang lumalabas na bagong model | Mali o walang API key | **Settings → API Key**, alisin at ilagay ulit |
| Ayaw sumagot ng AI | Naubos ang limit ng model | Pumili ng ibang model |

## 5. Mga config na puwedeng palitan

**Palitan ang password:** i-edit ang `~/start.sh`, patakbuhin ulit, at i-edit ang server sa app.
Gawin ito kapag may ibang nakakita ng password.

**Magdagdag ng API key:** sa app, **Settings → API Key** → piliin ang provider → i-paste → **Save**.
Sa server ito naka-save, hindi sa cellphone. Hindi nakalista ang Azure at Cloudflare AI Gateway
dahil hindi sapat sa kanila ang key lang.

**I-update ang OpenCode:**

```sh
npm install -g @opencode/cli@latest
bash ~/start.sh
```

**Limit ng libreng Codespaces:** 120 core-hours bawat buwan. Sa 2-core, 60 oras; sa 4-core, 30 oras.
Nakikita ang nagamit sa github.com/settings/billing.

**I-save ang gawa ng AI sa GitHub:** nasa Codespace lang ang gawa hanggang hindi ito na-push. Kapag
na-delete ang Codespace, mawawala ito.

```sh
git add -A
git status
git commit -m "Ano ang ginawa"
git push
```

Basahin ang listahan ng `git status` bago mag-commit, para walang masamang password o key.

## 6. Ano ang binago sa app

Nasa branch na `claude/blissful-maxwell-rhijur`. Makikita ang bawat linyang binago gamit ang
`git show` at ang numero ng commit.

| Commit | Ginawa | Bakit |
| --- | --- | --- |
| `505c99d` | `MIN_SDK` mula 33 naging 30 | Android 13 pataas lang ang tinatanggap, kaya “problem parsing the package” sa Android 11 |
| `ca11443` | Proteksiyon sa mga tawag na wala sa Android 11 | Magka-crash ang app kahit ma-install |
| `a564ada` | Pangalang Augop.47 | Hiling na bagong pangalan |
| `5d38bd3` | **Settings → API Key** | Walang lagayan ng key para sa AI models |
| `feat: start and stop…` | **Settings → Start Automatically** | Kailangang pumunta sa GitHub para buksan ang server |
| `feat: start a session in any GitHub repository` | **All Projects → GitHub Repositories** | Walang paraan para pumili ng repo sa app |

Ang pinakamahalagang ideya sa `ca11443`: bago gumamit ng bagong feature ng Android, tanungin muna ang
version ng cellphone.

```kotlin
if (Build.VERSION.SDK_INT >= 33) {
    // bagong paraan, Android 13 pataas
} else {
    // lumang paraan
}
```

Kapag may nakalimutan, sasabihin ito ng `lintDebug` bilang `NewApi` error.

## 7. Pagpapalit sa app

| Gustong palitan | File |
| --- | --- |
| Pinakamababang Android | `MIN_SDK` sa `build-logic/src/main/kotlin/OpenCodePlugins.kt` |
| Pangalan sa home screen | `app_name` sa `app/src/main/res/values/strings.xml` |
| Pangalan sa loob ng app | `APP_NAME` sa `core/src/main/kotlin/ai/opencode/core/ui/AppName.kt` |
| Pangalan sa Share menu | `android:label` sa `feature/system/src/main/AndroidManifest.xml` |
| Pangalan sa mga mensahe | Mga `strings*.xml` sa bawat `res/values*` (57 folder ng wika) |
| Icon | `app/src/main/res/drawable/ic_launcher_foreground.xml` at ang `ic_launcher_background` na kulay |
| API Key page | `feature/settings/src/main/kotlin/ai/opencode/feature/settings/ProviderKeysSettings.kt` |
| Awtomatikong bukas at sara | `server/src/main/kotlin/ai/opencode/server/CodespacesClient.kt`, `app/src/main/kotlin/ai/opencode/app/CodespaceStop.kt` |
| Mga tawag sa server para sa key | `requestConnectProviderKey` sa `server/src/main/kotlin/ai/opencode/server/live/LiveCatalog.kt` |

Para mahanap ang kahit anong text: `git grep -n "text na hinahanap"`

Para i-undo ang binago sa isang file na hindi pa naka-commit: `git restore path/ng/file`

## 8. Pag-build ng sariling APK

Gumamit ng Codespace para sa repo ng app, na 4-core at 16 GB ang RAM. Kulang ang 2-core, dahil hanggang
5 GB ang ginagamit ng Gradle at Kotlin. Mas mabilis nitong inuubos ang libreng oras.

### Setup, isang beses

```sh
git checkout claude/blissful-maxwell-rhijur
sudo apt-get update && sudo apt-get install -y openjdk-17-jdk-headless unzip
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64
export ANDROID_HOME=$HOME/android-sdk
mkdir -p $ANDROID_HOME/cmdline-tools
curl -fLo /tmp/tools.zip https://dl.google.com/android/repository/commandlinetools-linux-13114758_latest.zip
unzip -q /tmp/tools.zip -d $ANDROID_HOME/cmdline-tools
mv $ANDROID_HOME/cmdline-tools/cmdline-tools $ANDROID_HOME/cmdline-tools/latest
yes | $ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager "platform-tools" "platforms;android-37.1" "build-tools;36.0.0" "ndk;28.2.13676358" "cmake;3.31.6"
```

### Build

```sh
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64
export ANDROID_HOME=$HOME/android-sdk
./gradlew :app:assembleDebug
```

Nasa `app/build/outputs/apk/debug/app-debug.apk` ang APK. Sa Codespace, pindutin nang matagal ang file at
piliin ang **Download**.

### I-check bago gamitin

```sh
./gradlew lintDebug testDebugUnitTest --continue
python3 scripts/translations.py all
```

Kapag `AgentFileLoadingTests` lang ang bumagsak, ulitin ito nang mag-isa. May 50 ms itong limit at
bumabagsak kapag puno ang CPU:

```sh
./gradlew :feature:media:testDebugUnitTest
```

### Signing key

Tinatanggap lang ng Android ang update kapag pareho ang signing key ng luma at bagong APK. Nasa
`~/.android/debug.keystore` ang key. Kapag wala, gagawa ang Gradle ng bago at kailangang i-uninstall ang
lumang app. Itago ang file na ito, at huwag i-commit sa repo.

### Mga error sa build

| Error | Ayos |
| --- | --- |
| `SDK location not found` | Ulitin ang `export ANDROID_HOME=...` |
| `429` o hindi ma-download ang plugin | `mkdir -p ~/.gradle/init.d && cp .github/gradle/maven-mirror.init.gradle.kts ~/.gradle/init.d/` |
| `NewApi` sa lint | Lagyan ng `Build.VERSION.SDK_INT` na check |
| Biglang namatay ang Gradle | Kulang ang RAM. Gumamit ng mas malaking Codespace |
| `e: file:///...` | Error sa code. Nasa dulo ng path ang numero ng linya |

Basahin ang **unang** error, hindi ang huli. Madalas, bunga lang nito ang mga kasunod.

## 9. Mga salitang dapat malaman

| Salita | Kahulugan |
| --- | --- |
| **Server** | Program na naghihintay at sumasagot sa ibang program |
| **Port** | Numero ng pinto papunta sa program sa loob ng computer |
| **Codespace** | Computer sa cloud ng GitHub |
| **Terminal** | Lugar para mag-type ng command |
| **API key** | Password para magamit ang AI ng isang provider |
| **APK** | Installer ng Android app |
| **SDK / API level** | Numero ng version ng Android. 30 = Android 11, 33 = Android 13 |
| **Branch / commit / push** | Kopya ng code / naka-save na pagbabago / pagpapadala nito sa GitHub |
