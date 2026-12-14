# Wersje testowe i publiczne

## Jak działa prywatny kanał TEST

Wersje TEST są przeznaczone wyłącznie dla kont zapisanych w Firestore:
- aplikacja TEST sprawdza konto w `betaTesters/{UID}`;
- tylko dokument z polem `active: true` odblokowuje aplikację TEST;
- APK i metadane aktualizacji są przechowywane w Firebase Storage pod `beta/releases/`;
- reguły Firebase Storage sprawdzają konto testera bezpośrednio po stronie serwera;
- kompilacje TEST nie są publikowane jako GitHub Releases ani jako publiczne artefakty Actions.

Zwykła aplikacja PUBLIC nie sprawdza listy testerów i nadal pobiera publiczne aktualizacje z GitHub Releases.

## 1. Dodanie konta testera w Firebase

1. Użytkownik musi mieć konto w aplikacji (Firebase Authentication).
2. Otwórz Firebase Console → Authentication → Users i skopiuj UID jego konta.
3. Otwórz Firestore Database i utwórz kolekcję `betaTesters`.
4. Utwórz dokument, którego **ID jest dokładnie UID użytkownika**.
5. Dodaj pole:
   - `active` — Boolean — `true`
   - opcjonalnie `label` — String — np. `Tester 1`
   - opcjonalnie `addedAt` — Timestamp.

Aby odebrać dostęp, ustaw `active: false` albo usuń dokument. Zmiana jest wykrywana przez aplikację TEST.

## 2. Reguła Firestore

Wklej poniższy fragment wewnątrz istniejącego bloku
`match /databases/{database}/documents { ... }` w aktualnych regułach Firestore.
Nie zastępuj całego pliku reguł Firestore samym fragmentem.

Plik źródłowy: `firebase/beta-access-firestore-snippet.txt`.

**Ważne:** reguły Firestore sumują uprawnienia z pasujących bloków. Jeżeli masz ogólną regułę typu `allow write: if request.auth != null` obejmującą całą bazę, trzeba ją zawęzić tak, aby zwykły użytkownik nie mógł sam utworzyć ani zmienić dokumentu `betaTesters`.

## 3. Reguły Firebase Storage

W Firebase Console otwórz Storage → Rules i opublikuj reguły z pliku
`firebase/storage.rules`. Chronią one odczyt plików w `beta/releases/`:
- użytkownik musi być zalogowany;
- musi istnieć `betaTesters/{UID}`;
- dokument musi mieć `active: true`;
- klient aplikacji nie może wysyłać ani nadpisywać plików.

Przy pierwszym zapisaniu reguł łączących Storage z Firestore Firebase poprosi o włączenie dostępu między usługami. Zaakceptuj tę integrację. Reguły Storage w tym pliku domyślnie blokują inne ścieżki w bucket — jeżeli używasz ich do innych danych, scal odpowiednie istniejące reguły zamiast je usuwać.

## 4. Włączenie automatycznego wysyłania TEST z GitHub Actions

Workflow buduje APK i wysyła je bezpośrednio do prywatnego Firebase Storage. Nie publikuje APK TEST publicznie na GitHubie.

1. W Google Cloud utwórz konto usługi dla projektu `listazakupow-3c325`.
2. Nadaj mu rolę umożliwiającą zarządzanie obiektami w używanym bucket (najlepiej ograniczoną do tego bucketu, np. Storage Object Admin).
3. Wygeneruj klucz JSON tego konta usługi.
4. W GitHub → Settings → Secrets and variables → Actions utwórz sekret:
   - nazwa: `FIREBASE_SERVICE_ACCOUNT_JSON`
   - wartość: pełna zawartość pliku JSON.
5. Upewnij się, że Cloud Storage bucket `listazakupow-3c325.firebasestorage.app` jest aktywny.

Po kolejnym pushu do `feature/*` GitHub Actions nadpisze:
- `beta/releases/latest.apk`
- `beta/releases/latest.json`

Aplikacja TEST pobiera metadane i APK dopiero po autoryzacji testera. Jeśli sekret nie jest skonfigurowany, build zakończy kompilację, ale w logu pokaże ostrzeżenie i prywatna dystrybucja nie zostanie zaktualizowana.

## 5. Wydanie PUBLIC

Po przetestowaniu zmian i scaleniu pull requesta do `main`, workflow nadal tworzy zwykłe wydanie:
- tag: `vNUMER`
- nazwa: `ListaZakupow vNUMER`
- wydanie oznaczone jako Latest.

Wersje TEST i PUBLIC używają tego samego podpisu Androida, więc po teście wersję publiczną będzie można zainstalować jako aktualizację — o ile jej `versionCode` jest większy.

Wymagane sekrety podpisywania pozostają bez zmian:
- `KEYSTORE_BASE64`
- `KEYSTORE_PASSWORD`
- `KEY_ALIAS`
- `KEY_PASSWORD`

## Granica ochrony

Mechanizm blokuje pobieranie APK z oficjalnego kanału dla kont spoza listy i blokuje uruchomienie funkcji aplikacji TEST na takim koncie. Jak w przypadku każdego APK, osoba z uprawnieniami może jednak skopiować już pobrany plik i przekazać go dalej — sama aplikacja nie może temu całkowicie zapobiec.
