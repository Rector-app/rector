# De broncode van Rector

Je logt in Rector in met je schoolaccount. Daarom kan iedereen hier nakijken wat Rector precies doet.

De code is openbaar, maar niet vrij te gebruiken: je mag hem lezen en controleren, maar geen aangepaste versies verspreiden. Zie de [licentie](README.md#licentie).

## Waar gaan je gegevens heen?

| Wat | Waarheen | Waar in de code |
|---|---|---|
| Rooster, cijfers, berichten en de rest | Alleen de servers van Magister, en de bestandsopslag waar Magister naar verwijst | [`Accounts.java`](mod/java/nl/magistermod/Accounts.java) |
| Je inlog | Blijft op je telefoon, en gaat alleen mee naar de servers van Magister | [`Accounts.java`](mod/java/nl/magistermod/Accounts.java) |
| Controleren op updates (de patcher) | GitHub | [`UpdateCheck.java`](patcher/app/src/main/java/io/github/rector_app/patcher/UpdateCheck.java) |
| Feedback | Opent je eigen mail-app. Er wordt niets verstuurd tot jij op verzenden tikt | [`Feedback.java`](mod/java/nl/magistermod/Feedback.java) |

Ik krijg zelf niets binnen. GitHub telt wel hoe vaak elk bestand is gedownload, ook bij het controleren op updates. Dat aantal kan ik zien, en daarmee schat ik hoeveel mensen Rector gebruiken. Ik zie niet wie dat zijn.

Rector is een aangepaste versie van de Magister-app. Wat de Magister-app zelf doet, staat hier dus niet.

## Wat staat waar?

| Map | Wat |
|---|---|
| [`mod/java`](mod/java/nl/magistermod) | De toevoegingen aan de app: pagina's, meldingen, widgets en instellingen |
| [`mod/*.js`](mod) | De aanpassingen aan de agenda |
| [`patcher/engine`](patcher/engine/src/main/java/io/github/rector_app/engine) | Past de Magister-app aan, op je telefoon |
| [`patcher/app`](patcher/app/src/main/java/io/github/rector_app/patcher) | De Rector Patcher zelf |
| [`patcher/bundle-src`](patcher/bundle-src) | Op welke plekken Rector aan Magister vastzit |
| [`tests`](tests) | Automatische tests |

Er staat geen code van Magister in deze repository.

## Is de download echt van deze code gemaakt?

Dat kun je zelf nagaan. Je hebt een computer met Linux nodig, met Java 17 en Java 27, de Android SDK (platform 36 en build-tools 36.1.0), Python met Pillow en numpy, en Deno.

```
tools/compare.sh RectorPatcher.apk
```

Dit bouwt de patcher opnieuw en vergelijkt elk bestand met je download. Alleen de handtekening is anders, omdat de sleutel daarvoor geheim is.

Iets gevonden dat niet klopt? Mail **pyxelflux@fastmail.com**.
