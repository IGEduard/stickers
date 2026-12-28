# 7TV → pachete de stickere WhatsApp

`7tv_pack.py` ia emote-uri de pe [7tv.app](https://7tv.app/emotes), le convertește
după regulile WhatsApp și le pune direct în aplicație
(`Android/app/src/main/assets/<pachet>/` + `contents.json`).

Folderul `tools/` nu intră în APK; în APK intră doar `Android/app/src/main/assets`.

## Instalare (o singură dată)

```powershell
pip install -r tools/requirements.txt
```

Nu mai e nevoie de ffmpeg sau de pluginul AVIF: tool-ul descarcă varianta WebP de pe CDN-ul 7TV.

## Interfața web locală

Dublu-click pe `tools/start_ui.bat` sau:

```powershell
python tools/7tv_ui.py
```

Se deschide `http://127.0.0.1:8770` în browser.

- În stânga sunt toate pachetele. Le poți filtra și poți căuta după pachet, emote sau emoji.
- Click pe un pachet ca să vezi stickerele din el.
- Lipești link-urile și apeși **Verifică linkurile**. Vezi fiecare emote, pachetul în care ajunge și
  ce există deja. Aici poți schimba numele și emoji-urile sau poți scoate emote-uri din listă.
- **Adaugă** le convertește și le scrie în `assets`. Până atunci nu se adaugă nimic.
- Ca să ștergi stickere, dă click pe ele în pachet și apeși **Șterge**. Dacă le alegi pe toate,
  dispare tot pachetul. Altfel trebuie să rămână minim 3 (cerință WhatsApp).
  - **Anulează ștergerea** pune la loc ultima ștergere, cât timp serverul e pornit.
  - Fișierele șterse rămân în `tools/.trash` (ignorat de git), cu emoji-urile lor în `removed.json`.
    Poți goli folderul când vrei.
  - Iconița pachetului nu se schimbă, chiar dacă ștergi stickerul din care a fost făcută.
- Pentru mai multe pachete deodată, scrie numele pachetului pe un rând și link-urile sub el:

```text
animated cats
https://7tv.app/emotes/01F6MQ33FG000FFJ97ZB8MWV52

Pepe
https://7tv.app/emotes/...
```

Pagina folosește aceleași funcții ca linia de comandă, deci rezultatul e identic. Serverul răspunde
doar pe calculatorul tău. Îl oprești închizând fereastra lui. Dacă scripturile se actualizează cât
e pornit, pornește din nou `start_ui.bat`: versiunea nouă o înlocuiește pe cea veche.

## Cum arată link-urile

| Ce copiezi din browser | Exemplu |
| --- | --- |
| Pagina unui emote | `https://7tv.app/emotes/01F6MQ33FG000FFJ97ZB8MWV52` |
| Pagina unui set de emote-uri (tot setul) | `https://7tv.app/emote-sets/01JH0VF0VXCK1WM83GC8WFMCDR` |
| Doar ID-ul | `01F6MQ33FG000FFJ97ZB8MWV52` |
| Link direct de pe CDN | `https://cdn.7tv.app/emote/01F6MQ33FG000FFJ97ZB8MWV52/4x.webp` |

ID-ul e partea de 26 de caractere de la final. Pe 7tv.app deschizi emote-ul și copiezi adresa din bara browserului.

## Fișierul cu link-uri

Copiază `tools/emotes.example.txt` în `tools/emotes.txt` (e ignorat de git) și completează:

```text
[Cats]
https://7tv.app/emotes/01F6MQ33FG000FFJ97ZB8MWV52
https://7tv.app/emotes/01F6NACCD80006SZ7ZW5FMWKWK 🙏 😇
https://7tv.app/emotes/01F6NACCD80006SZ7ZW5FMWKWK name=PraygeCat

[Pepe]
https://7tv.app/emotes/...
```

- `[Cats]` e pachetul. Emote-urile statice merg în `Static_Cats`, cele animate în `Animated_Cats`.
  Tool-ul decide singur ce e static și ce e animat. O animație ale cărei cadre ies identice după
  conversie devine sticker static.
- Un pachet existent poate fi scris oricum: `[cats]`, `[Animated Cats]` sau `animated cats`, fără
  paranteze. Un pachet nou are nevoie de paranteze sau de `animated`/`static` în față.
- Dacă pachetul există, emote-urile se adaugă la final și `image_data_version` crește automat,
  ca WhatsApp să reîncarce pachetul.
- Dacă pachetul are 30 de stickere, continuă în `Static_Cats_2`, `Static_Cats_3` etc.
- League of Legends are două nume vechi, care nu mai pot fi schimbate: `Static_LeagueOfLegends` și
  `Animated_LoL`. Țin de același pachet: `[League of Legends]` și `[LoL]` ajung amândouă în ele
  (`FAMILY_ALIASES` în `7tv_pack.py`).
- Un pachet nou se creează doar cu minim 3 stickere (cerință WhatsApp). Iconița pachetului
  (`tray_image.png`, 96×96) se face din primul sticker.
- După link poți pune până la 3 emoji. Dacă nu pui, tool-ul le ghicește din numele emote-ului
  (`catJAM` → 💃 🐱, `pepeLaugh` → 😂 🐸).
- `name=AltNume` schimbă numele fișierului. E util când există deja un sticker cu același nume.
- Emote-urile care există deja în pachet sunt sărite înainte de descărcare. Poți păstra un singur
  fișier, în care adaugi link-uri noi și îl rulezi din nou: se procesează doar cele noi.

## Comenzi

```powershell
# Adaugă tot ce e în fișier
python tools/7tv_pack.py add tools/emotes.txt

# Doar previzualizare: fișierele ajung în tools/output, assets rămân neatinse
python tools/7tv_pack.py add tools/emotes.txt --dry-run

# Câteva link-uri direct din linia de comandă
python tools/7tv_pack.py add --pack Cats https://7tv.app/emotes/01F6MQ33FG000FFJ97ZB8MWV52

# Verifică toate pachetele după regulile WhatsApp
python tools/7tv_pack.py validate

# Recomprimă stickerele existente, ca aplicația să fie mai mică
python tools/7tv_pack.py optimize

# Doar arată cât s-ar câștiga, sau doar pentru câteva pachete
python tools/7tv_pack.py optimize --dry-run
python tools/7tv_pack.py optimize Animated_Cats Static_Cats
```

Opțiuni pentru `add`:

| Opțiune | Ce face |
| --- | --- |
| `--dry-run` | Doar previzualizare, fără să modifice assets. |
| `--jobs N` | Câte conversii rulează în paralel. Implicit, câte nuclee are procesorul. |
| `--margin N` | Marginea transparentă în jurul emote-ului, în pixeli. Implicit 16. |
| `--no-crop` | Nu taie marginile transparente ale emote-ului înainte de mărire. |

După `add`, rulează aplicația și crește `versionCode`/`versionName` în
`Android/app/build.gradle` înainte de un release nou.

## Ce face conversia

- Descarcă `4x.webp` (128 px, cea mai mare rezoluție de pe 7TV) în paralel și îl păstrează în
  `tools/.cache`, ca rulările următoare să nu mai descarce nimic.
- Taie marginile transparente, mărește emote-ul la 512×512 și îl centrează, cu 16 px margine.
- Țintește calitatea la care stickerul arată la fel, nu calitatea maximă care încape în limita
  WhatsApp. Stickerele se văd mici, iar fiecare KB ajunge în download-ul aplicației.
- **Static:** WebP la calitate 75 (mai mică doar dacă nu încape în 100 KB).
- **Animat:** WebP de maxim 500 KB, cadre de minim 8 ms, maxim 10 s.
  - Calitate între 35 și 50, căutată binar, în loc să încerce toate valorile pe rând.
  - Animațiile mai rapide de ~33 cadre/s păstrează 1 din 2 cadre (rămân la minim 16 cadre/s).
  - Dacă tot nu încape, păstrează 1 din 2 (sau 3, 4) cadre. Viteza animației rămâne aceeași.
- Rulează conversiile pe toate nucleele, apoi validează pachetele atinse.
  Ca reper: 47 de emote-uri (25 animate) au durat ~30 s pe 12 nuclee.

Limită: 7TV oferă maxim 128 px, așa că stickerele sunt mărite de 4 ori și pot fi ușor neclare.

## Ce face `optimize`

Recomprimă stickerele care sunt deja în aplicație, de exemplu pe cele făcute înainte de setările
de mai sus.

- Încearcă mai multe calități, de la mică la mare, și o alege pe cea mai mică la care stickerul
  arată la fel. Diferența față de fișierul curent se măsoară doar pe pixelii vizibili: minim 39 dB
  PSNR pe cel mai slab dintre 8 cadre verificate.
- Animațiile mai rapide de ~33 cadre/s păstrează 1 din 2 cadre, ca la conversie.
- Un fișier se înlocuiește doar dacă iese cu cel puțin 10% mai mic. Altfel rămâne neatins.
- La final validează pachetele. Originalele rămân în istoricul git.
- `image_data_version` crește o dată la fiecare pachet în care s-a înlocuit cel puțin un fișier, ca
  WhatsApp să reîncarce pachetul la cine îl are deja. La final scrie care pachete sunt. Cu
  `--dry-run` nu se schimbă nimic.
