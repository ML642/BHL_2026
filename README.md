<div align="center">

# RubbleMesh

### Gdy znika łączność, telefony tworzą własną sieć.

Poszukiwanie osób pod gruzami: SOS przekazywane przez pobliskie telefony, chronione profile i narzędzia dla ratowników.

**BEST Hacking League 2026 · Software · „Cyfrowa Tarcza: Systemy Odporne na Kryzys”**

**Działanie offline · Android 8.0+ · Wieloskokowa sieć mesh · Lokalizator BLE**

[Problem](#problem) · [Rozwiązanie](#rozwiązanie) · [Interfejs](#interfejs) · [Architektura](#architektura) · [Technologie](#technologie) · [Uruchomienie](#uruchomienie)


*Prototyp hackathonowy. Ilustracja przygotowana do prezentacji projektu.*

</div>

## Problem

Po zawaleniu się budynku człowiek może znaleźć się pod gruzami z działającym telefonem, ale bez sieci komórkowej i internetu. Ratownicy muszą odebrać wezwanie pomocy, ustalić, kto potrzebuje jej w pierwszej kolejności, i zawęzić obszar poszukiwań.

| Przeszkoda | Co jest potrzebne na miejscu |
|---|---|
| Uszkodzona lub niedostępna infrastruktura łączności | Przekazywanie SOS między urządzeniami bez dostępu do serwera |
| Brak informacji o poszkodowanych | Dane o członkach rodziny i pilnych potrzebach |
| Nieznane położenie osoby pod gruzami | Wskazówki na podstawie lokalizacji i siły sygnału telefonu |
| Ograniczony poziom naładowania baterii | Tryb oszczędzania energii po odebraniu danych przez ratownika |

## Rozwiązanie

**RubbleMesh zamienia pobliskie telefony w lokalną sieć pomocy.** Każdy telefon przechowuje odebrane wiadomości i przekazuje je sąsiadom. Dzięki temu SOS może dotrzeć do ratownika przez kilka urządzeń pośredniczących, nawet gdy nie ma między nimi bezpośredniej łączności.

```text
 A · Poszkodowany     B · Przekaźnik      C · Przekaźnik      D · Ratownik
        SOS  ───────────────────▶ ──────────────────▶ ───────────────▶
             ◀─────────────────── ◀────────────────── ◀── DOWNLOADED / RING
```

1. **Przed zdarzeniem:** użytkownik instaluje aplikację, uzupełnia profil i wyraża zgodę na przetwarzanie danych.
2. **W razie zagrożenia:** jedno naciśnięcie SOS uruchamia nadawanie; przypadkowe uruchomienie można anulować w ciągu 5 sekund.
3. **W drodze do ratownika:** pobliskie telefony przekazują podpisane rekordy z zaszyfrowanym profilem.
4. **Na miejscu poszukiwań:** ratownik odszyfrowuje profil, widzi priorytet i korzysta z lokalizatora „ciepło / zimno” opartego na BLE RSSI.
5. **W sztabie:** po synchronizacji dostępne są mapa, priorytety i statusy akcji ratunkowej.

Lokalna sieć mesh i poszukiwanie nie wymagają internetu. Przesłanie podsumowania do sztabu wymaga połączenia telefonu ratownika z serwerem HQ. Do wyświetlenia podkładu mapowego w panelu WWW potrzebny jest internet.

## Dla kogo

| Rola | Możliwości |
|---|---|
| **Poszkodowany** | Zaszyfrowany profil, duży przycisk SOS, anulowanie w ciągu 5 sekund, status nadawania |
| **Osoba bezpieczna** | Tryb „I'm safe — help relay”: telefon pomaga przekazywać cudze SOS |
| **Ratownik** | Import kluczy, lista według priorytetu, profil, lokalizator, potwierdzenie odbioru i syrena |
| **Sztab** | Panel WWW, mapa, graf sąsiednich urządzeń, przydzielenie zespołu i oznaczenie wydobycia poszkodowanego |

Jeden APK łączy role Civilian i Rescuer. Odszyfrowywanie jest dostępne po zaimportowaniu zestawu kluczy ratownika.

## Interfejs

### Android: SOS i pomoc sąsiadom

![Koncepcyjne ekrany SOS i przekazywania sygnałów z prezentacji](docs/readme/civilian-concept.png)

*Makieta z prezentacji, a nie zrzut ekranu z APK. Obecny interfejs Compose używa czerwono-białej palety, dużych przycisków i krótkich komunikatów. Rzeczywiste zrzuty ekranu z Androida nie zostały jeszcze dodane do repozytorium.*

- **SOS:** jedno naciśnięcie, 5 sekund na anulowanie i czytelny status wysyłania.
- **Relay:** przekazywanie cudzych sygnałów bez dostępu do treści profili.
- **Rescuer:** lista poszkodowanych, karta potrzeb i przejście do poszukiwania.
- **Finder:** zmiany siły sygnału BLE, wskazówki dźwiękowe i polecenie Ring.

### HQ: graf sieci i lista poszkodowanych

![Zrzut ekranu panelu WWW RubbleMesh HQ z danymi demonstracyjnymi](docs/readme/hq-dashboard.png)

*Zrzut rzeczywistego interfejsu HTML/JS z `backend/src/main/resources/static`, uruchomionego lokalnie z danymi syntetycznymi. Przedstawia sposób wyświetlania danych, a nie wyniki testów terenowych ani synchronizację na żywo.*

Panel pokazuje priorytet, stan i ostatnie informacje o urządzeniach. Statusy akcji: **DETECTED → TEAM_ASSIGNED → EXTRACTED**. Graf przedstawia obserwacje sąsiadów BLE; rozmieszczenie węzłów na grafie nie jest mapą ich fizycznych współrzędnych.

## Architektura

```mermaid
flowchart LR
    subgraph FIELD["Na miejscu zdarzenia · bez internetu"]
        A["A · Poszkodowany<br/>Zaszyfrowany profil + SOS"]
        B["B · Przekaźnik<br/>Przechowywanie i przekazywanie"]
        C["C · Przekaźnik<br/>Przechowywanie i przekazywanie"]
        D["D · Ratownik<br/>Odszyfrowanie · Priorytet · Lokalizator"]
        A <-->|"Nearby · rekordy i polecenia"| B
        B <-->|"Nearby · rekordy i polecenia"| C
        C <-->|"Nearby · rekordy i polecenia"| D
        A -.->|"BLE · obecność i RSSI przy zbliżaniu"| D
    end
    subgraph HQ["Sztab · dostępny przez sieć"]
        API["Spring Boot REST API"]
        DB[("H2 · podsumowania i statusy")]
        WEB["Panel WWW · Leaflet<br/>Mapa · Lista · Graf"]
        API --> DB
        API -->|"SSE · aktualizacje"| WEB
        WEB -->|"REST · zmiana statusu"| API
    end
    D -->|"POST /api/sync · pola pochodne"| API
```

### Dwa kanały radiowe

| Kanał | Co przesyła | Cel |
|---|---|---|
| **Beacon BLE** | Jawny pakiet: ID, tryb, poziom baterii, przybliżona pozycja i piętro | Wykrywanie urządzeń i lokalizowanie na podstawie siły sygnału |
| **Nearby Connections · P2P_CLUSTER** | Podpisane rekordy z zaszyfrowanymi profilami oraz polecenia ratownika | Wymiana danych przez łańcuch pobliskich telefonów |

Sieć mesh powstaje na poziomie aplikacji: każdy węzeł porównuje zbiór rekordów z sąsiadami i przekazuje brakujące dane. Odebrane dane są zachowywane na potrzeby kolejnych kontaktów — to podejście **store-and-forward**. Dostarczenie wiadomości zależy od istnienia łańcucha kontaktów między urządzeniami.

Wspólny moduł [`protocol/`](protocol) definiuje formaty binarne, kodowanie pozycji, `dataHash` i obliczanie priorytetu. Android i backend dołączają go przez Gradle composite build, aby korzystać z jednej implementacji protokołu.

### Potwierdzenie odbioru i oszczędzanie baterii

Polecenia `DOWNLOADED`, `RING` i `RING_STOP` podpisuje ratownik. Przechodzą przez tę samą sieć mesh i są powiązane z konkretną sesją SOS.

Telefon w trybie SOS przechodzi do **BEACON_ONLY**, gdy potwierdzono odbiór **wszystkich** przechowywanych przez niego rekordów SOS, także cudzych. Beacon nadal działa; po wykryciu ratownika sieć mesh włącza się tymczasowo ponownie, aby odebrać polecenia.

## Technologie

| Warstwa | Stos technologiczny | Rola w projekcie |
|---|---|---|
| Android | **Kotlin · Jetpack Compose · Material 3** | Jeden APK, role użytkownika i ratownika, Android 8.0+ / API 26 |
| Łączność lokalna | **Google Nearby Connections · P2P_CLUSTER** | Połączenia między pobliskimi urządzeniami i gossip |
| Beacony i poszukiwanie | **Bluetooth LE · AdvertisingSet · BluetoothLeScanner** | 27-bajtowy beacon, wykrywanie, lokalizator RSSI |
| Wspólny protokół | **Java 17 · Gradle composite builds** | Formaty wiadomości, pozycja, skrót danych, priorytet |
| Kryptografia | **Google Tink 1.24.0 · HPKE · Ed25519** | Szyfrowanie profili i podpisy rekordów / poleceń |
| Ochrona lokalna | **Android Keystore · AEAD** | Ochrona profilu i materiału kluczowego na urządzeniu |
| Przechowywanie danych mesh | **Binarny plik migawki** | Zachowanie podpisanych rekordów i poleceń między uruchomieniami |
| Lokalizacja | **FusedLocationProviderClient** | Pozycja przy SOS; aktualna pozycja ratownika przy synchronizacji z HQ |
| Backend | **Java 21 · Spring Boot 3 · H2** | REST API, podsumowania, statusy i przechowywanie na dysku |
| Panel WWW | **HTML · CSS · JavaScript · Leaflet · SSE** | Mapa i aktualizacje bez osobnego procesu budowania frontendu |
| Testy | **JUnit · Spring Boot Test · wektory referencyjne** | Protokół, gossip, tryby, filtr RSSI i reguły HQ API |

Obecna wersja protokołu transmisji to **v2**. Urządzenia z v1 i v2 są niekompatybilne: podczas demonstracji wszystkie telefony muszą używać tej samej wersji aplikacji i tych samych kluczy publicznych.

## Ochrona danych

- **Profil jest szyfrowany dla ratownika:** HPKE oparte na X25519 / HKDF-SHA256 / AES-128-GCM. Telefony pośredniczące przekazują szyfrogram.
- **Rekordy i polecenia są podpisywane Ed25519:** podpisy są weryfikowane przed scaleniem danych w magazynie.
- **Kopia lokalna jest chroniona przez AEAD z kluczem zabezpieczonym w Keystore.** Odszyfrowane profile po stronie ratownika pozostają w pamięci aplikacji.
- **HQ nie otrzymuje pełnego profilu:** tylko pola pochodne, w tym priorytet, tagi potrzeb, pozycję i status. Tagi również mogą być danymi wrażliwymi.
- **Dane medyczne wymagają wyraźnej zgody** podczas uzupełniania profilu; uwzględnia to proces rejestracji.
- **Klucze prywatne są wykluczone z Git:** `keys/private/` służy do prywatnego przekazania zestawu ratownikowi.

Beacon BLE jest jawny i nieuwierzytelniony: można go podrobić. Nie zawiera danych medycznych. Podpisy chronią rekordy i polecenia sieci mesh.

## Uruchomienie

### Wymagania

- JDK 17 do budowania aplikacji Android i JDK 21 dla backendu; każdy projekt zawiera Gradle Wrapper.
- Android SDK 35; do demonstracji łączności radiowej — fizyczne urządzenia z Androidem, BLE i Google Play Services.
- Do scenariusza `A ↔ B ↔ C ↔ D` — cztery telefony i komputer z serwerem HQ.
- Telefon ratownika musi mieć dostęp sieciowy do komputera podczas synchronizacji.

### 1. Klucze zespołu

Publiczne klucze demonstracyjne znajdują się już w [`keys/public/`](keys/public). Jeśli zespół ich używa, potrzebuje odpowiadającego im prywatnego zestawu ratownika.

Dla nowego zespołu klucze generuje się **jeden raz**, przed zbudowaniem APK. Zadanie odmawia nadpisania istniejących kluczy:

```powershell
cd backend
.\gradlew.bat generateKeys
cd ..
```

Pliki publiczne trafiają do repozytorium; `keys/private/rescuer_bundle.json` jest przekazywany ratownikowi prywatnie. Aplikacje na wszystkie telefony są budowane z tą samą parą kluczy publicznych.

### 2. Serwer i panel WWW

Z katalogu głównego repozytorium, w osobnym terminalu:

```powershell
cd backend
.\gradlew.bat bootRun
```

Otwórz **http://localhost:8080**. Lokalny demonstracyjny klucz API to `rubblemesh-demo`; można go zmienić zmienną `RM_API_KEY` przed uruchomieniem. Klucz API do HQ i zestaw kluczy kryptograficznych ratownika to odrębne elementy.

### 3. Budowanie i instalacja APK

Z katalogu głównego repozytorium:

```powershell
cd android
.\gradlew.bat assembleDebug
adb devices
adb -s <serial> install -r app/build/outputs/apk/debug/app-debug.apk
cd ..
```

Powtórz instalację dla każdego telefonu. Przyznaj wymagane uprawnienia i sprawdź ekran gotowości, w tym Bluetooth, lokalizację i optymalizację baterii.

Na telefonie ratownika wybierz **Rescuer**, zaimportuj zestaw przez systemowy wybór pliku i usuń plik źródłowy po imporcie. Przy przesyłaniu przez ADB, z katalogu głównego repozytorium:

```powershell
adb -s <rescuer-serial> push keys/private/rescuer_bundle.json /sdcard/Download/
```

W Settings ustaw HQ URL: `http://<LAN-IP-komputera>:8080` oraz odpowiedni klucz API. Na telefonach poszkodowanego i przekaźników wybierz **Civilian** i uzupełnij profil.

W systemach Linux/macOS uruchamia się te same zadania przez `./gradlew` zamiast `.\gradlew.bat`.

## Demonstracja w 5 minut

| Telefon | Rola | Dozwoleni sąsiedzi w trybie demonstracyjnym |
|---|---|---|
| **A** | Poszkodowany, telefon schowany w torbie | B |
| **B** | Przekaźnik | A, C |
| **C** | Przekaźnik | B, D |
| **D** | Ratownik | C |

W Settings włącz ograniczenie połączeń do wybranych sąsiadów na każdym telefonie. Krótkie ID urządzenia jest widoczne w prawym górnym rogu; długie naciśnięcie otwiera ekran diagnostyczny.

1. Na A naciśnij **SOS** i pokaż okno anulowania.
2. Na B i C włącz **I'm safe — help relay**; na D rozpocznij poszukiwanie.
3. Na D pokaż rekord A otrzymany przez sąsiadów, jego priorytet i profil.
4. Naciśnij **Mark downloaded**: polecenie przechodzi `D → C → B → A`; po potwierdzeniu wszystkich przechowywanych SOS telefon A przechodzi do **BEACON_ONLY**.
5. Otwórz **Find**, zbliż się do A i pokaż zmianę sygnału; naciśnij **Ring**, aby uruchomić syrenę i sygnał świetlny.
6. Wykonaj **Sync**, otwórz HQ i zmień status z **DETECTED** na **TEAM_ASSIGNED**.

Pełny scenariusz i podział ról: [`docs/PLAN.md`](docs/PLAN.md#demo-script-5-min).

## Dodatkowe scenariusze

Kod uwzględnia również funkcje z planu rozszerzeń. Ich działanie na konkretnych telefonach należy sprawdzić osobno od głównego scenariusza:

- **Auto-relay:** wykrywanie beacona SOS w tle i automatyczne włączanie przekazywania z uwzględnieniem ograniczeń Androida.
- **Guard mode:** silne wstrząsy uruchamiają 60-sekundowe odliczanie; brak odpowiedzi użytkownika uruchamia SOS. Barometr pozwala oszacować zmianę wysokości.
- **Direction finder:** szacowanie kierunku na podstawie zmian RSSI podczas obracania się z telefonem przy klatce piersiowej.
- **Mesh graph:** wyświetlanie sąsiadów BLE w aplikacji ratownika i HQ na podstawie rekordów protokołu v2.
- **Quick Settings SOS:** szybki dostęp do SOS przez kafelek systemowy.

## Struktura repozytorium

```text
protocol/     Wspólny protokół Java, priorytet, kodowanie i wektory referencyjne
android/      Kotlin / Compose, kryptografia, BLE, mesh, lokalizator i synchronizacja z HQ
backend/      Spring Boot API, H2 i zadanie generateKeys
  src/main/resources/static/   Panel WWW HQ bez osobnego budowania
keys/public/  Klucze publiczne dołączane do APK
keys/private/ Prywatny zestaw ratownika; wykluczony z Git
spike-mesh/   Eksperymentalna weryfikacja Nearby Connections
docs/         Specyfikacja, plan, wektory testowe i materiały prezentacji
```

## Testy

Poniższe polecenia uruchamia się z katalogu głównego repozytorium w PowerShell:

```powershell
Push-Location protocol
.\gradlew.bat test
Pop-Location

Push-Location android
.\gradlew.bat testDebugUnitTest
Pop-Location

Push-Location backend
.\gradlew.bat test
Pop-Location
```

Testy obejmują kodowanie i wektory referencyjne, gossip na symulowanych telefonach, rozsyłanie poleceń, reguły przejść między trybami i HQ API. Symulacje uzupełniają testy na fizycznych telefonach; nie potwierdzają łączności radiowej przez rzeczywiste gruzy.

## Ograniczenia

- **Tylko Android.** iOS jest poza zakresem projektu ze względu na ograniczenia nadawania BLE w tle.
- Aplikacja i profil muszą być przygotowane **przed zdarzeniem**; urządzenia bez aplikacji nie stają się węzłami sieci.
- Beton i zbrojenie osłabiają Bluetooth. Orientacyjny zasięg ze specyfikacji wynosi od kilku do około 20 metrów, bez gwarancji dla konkretnych gruzów.
- Lokalizator pokazuje tendencję zmian sygnału, a nie dokładną odległość. Do ostatecznego ustalenia położenia potrzebne są syrena, urządzenia akustyczne lub psy poszukiwawcze.
- Przekazywanie SOS zależy od dostępnych sąsiadów; po przerwaniu łańcucha dane czekają na kolejny kontakt.
- Kompas i barometr dostarczają przybliżonych wskazówek; metal, zmiany ciśnienia i ruch mogą zniekształcać wynik.
- W demonstracji używany jest wspólny klucz ratowników. Wdrożenie wymaga zarządzania dostępem, osobnych kluczy zespołów i ich rotacji.
- To prototyp hackathonowy; gotowość do rzeczywistej akcji ratunkowej wymaga osobnych testów terenowych.

## Dokumentacja

| Dokument | Zawartość |
|---|---|
| [Specyfikacja techniczna](docs/SPEC.md) | Formaty, klucze, tryby, gossip, lokalizator i HQ API — główne źródło decyzji technicznych |
| [Plan i demonstracja](docs/PLAN.md) | Role zespołu, etapy i scenariusz pokazu |
| [Wektory testowe](docs/test-vectors.md) | Referencyjne wiadomości protokołu |
| [Zasady dla agentów programistycznych](AGENTS.md) | Ograniczenia i zasady pracy z repozytorium |

Materiały README znajdują się w [`docs/readme/`](docs/readme). Zrzut panelu WWW można odtworzyć skryptem [`capture_dashboard.py`](docs/readme/capture_dashboard.py) z zainstalowanym Chromium; okładka i makieta pochodzą z lokalnych materiałów prezentacji.
