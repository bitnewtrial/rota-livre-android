# Rota Livre Android (v0.1, MVP)

Navegação para São Paulo que evita ruas com feiras livres ativas.

## Arquitetura

- **Android nativo (Kotlin)** + **Mapbox Navigation SDK v3** (câmera, seta, voz, progresso, segundo plano).
- **Motor Rota Livre** em Kotlin puro (`app/src/main/java/br/com/rotalivre/engine/`), portado da versão web.
  Testado com resultado idêntico ao original em 3.000 trajetos sobre as 975 feiras reais.
- O recálculo automático e as alternativas do SDK ficam **desligados**. Toda rota (inicial ou de
  recálculo) é pedida a uma `RouteAuthority` e só entra no SDK por `MainActivity.setActiveRoute`.
- Duas autoridades (`navigation/RouteAuthority.kt`):
  - `ConventionalAuthority`: navegação convencional (Marco B). **Padrão atual.**
  - `FairEngineAuthority`: motor de feiras (Marco D). Liga com `-PFAIR_ENGINE_ENABLED=true`.
  A troca não altera a navegação nem o motor.

### Como o motor escolhe a rota
1. Pede a rota à Mapbox Directions excluindo até 50 feiras ativas relevantes (`exclude=point`).
2. Valida todas as candidatas contra todas as feiras ativas (raio de 120 m, mesma regra da web).
3. Se nenhuma passar, repete priorizando as feiras que reprovaram.
4. Se ainda falhar, tenta corredores laterais de contorno (plano B da web).
5. Sem rota segura em 10 s: avisa o motorista. Nunca aceita em silêncio rota que cruze feira.

No recálculo, a origem é a posição atual e o rumo do carro (quando em movimento).

## Build

O APK é gerado pelo GitHub Actions (`.github/workflows/android.yml`) a cada push na `main`.
Baixe em **Actions → execução mais recente → Artifacts → rota-livre-N**.

Segredos do repositório (Settings → Secrets and variables → Actions):

| Segredo | Obrigatório | O que é |
|---|---|---|
| `MAPBOX_ACCESS_TOKEN` | Sim | Token **público** (`pk.…`) da conta Mapbox |
| `MAPBOX_DOWNLOADS_TOKEN` | Só se o download do SDK pedir | Token **secreto** (`sk.…`) com escopo `Downloads:Read` |
| `RL_TEST_KEYSTORE_B64` | Recomendado | Chave de teste (.jks) em base64 |
| `RL_TEST_KEYSTORE_PASSWORD`, `RL_TEST_KEY_PASSWORD` | Com a chave | Senha da chave de teste |
| `RL_TEST_KEY_ALIAS` | Com a chave | `rl-test` |

Build local: Android Studio, com `MAPBOX_ACCESS_TOKEN=pk...` em `~/.gradle/gradle.properties`.

Nenhuma chave de assinatura fica no repositório. Com os segredos `RL_TEST_*`, todos os APKs saem com a
mesma chave de teste e uma versão instala por cima da outra. Sem eles, cada build usa uma chave de
debug temporária (é preciso desinstalar antes de instalar o novo). A publicação na Play Store usará
outra chave, criada só nessa etapa.

## Diagnóstico

Cada viagem gera um arquivo JSON Lines em `files/diagnostics/` (GPS bruto e corrigido, progresso,
saídas de rota, recálculos com tempo e resultado de cada tentativa). O botão **Diagnóstico** compartilha
o último arquivo pelo WhatsApp, e-mail etc.

## Limitações conhecidas (v0.1)

- Base de feiras estática (`assets/feiras.json`, setembro/2026) e sem horários: a feira bloqueia o dia inteiro.
- Feira representada por ponto + raio de 120 m (achado D3 da auditoria).
- Busca de endereço simples (Mapbox Geocoding), sem favoritos.
