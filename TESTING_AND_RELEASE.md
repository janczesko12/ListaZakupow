# Wydania testowe i publiczne

## Wersja testowa

Każdy push do gałęzi o nazwie zaczynającej się od `feature/` uruchamia workflow **Android Build**.

Workflow buduje podpisany APK i tworzy na GitHubie wydanie oznaczone jako **Pre-release**:
- tag: `test-vNUMER`
- nazwa: `ListaZakupow TEST vNUMER`
- nazwa wersji widoczna w Androidzie: `TEST-NUMER`

APK pobierz z sekcji **Assets** tego wydania. Instaluj je na telefonie testowym i sprawdź wszystkie zmiany.

## Wersja publiczna

Po przetestowaniu zmian i scaleniu pull requesta do gałęzi `main`, workflow automatycznie buduje podpisany APK i publikuje zwykłe wydanie:
- tag: `vNUMER`
- nazwa: `ListaZakupow vNUMER`
- wydanie jest oznaczone jako najnowsze (Latest).

Nie scalaj zmian do `main`, dopóki testy na telefonie nie zakończą się pomyślnie. Samo utworzenie wersji TEST nie publikuje wersji publicznej.

## Podpis i aktualizacje

Wersje TEST i PUBLICZNA korzystają z tego samego klucza podpisywania, dlatego można instalować TEST jako aktualizację oficjalnej aplikacji, a następnie zastąpić ją wydaniem publicznym bez odinstalowywania.

Workflow używa istniejących sekretów repozytorium:
- `KEYSTORE_BASE64`
- `KEYSTORE_PASSWORD`
- `KEY_ALIAS`
- `KEY_PASSWORD`

Nie usuwaj ani nie zmieniaj klucza podpisywania. Bez niego Android nie zaakceptuje aktualizacji aplikacji.

Numery `versionCode` są zwiększane w ramach jednego workflow, niezależnie od gałęzi. Testowa kompilacja ma większy numer niż wcześniejsze wydania, aby można ją było bezpiecznie aktualizować.

## Widoczność

Repozytorium jest publiczne, dlatego wydania TEST również będą widoczne na GitHubie dla innych osób. Są oznaczone jako **Pre-release** i nie zastępują najnowszego wydania publicznego.
