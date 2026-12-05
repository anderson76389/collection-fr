<div align="center">

# 📚 Collection FR

### Extensions manga, manhwa et webtoon pour Mihon

**Ton dépôt personnel d'extensions : indépendant, organisé et orienté lecture en français.**

[![Mihon](https://img.shields.io/badge/Compatible-Mihon-6366F1?style=for-the-badge)](https://mihon.app/)
[![Langue](https://img.shields.io/badge/Langue-Fran%C3%A7ais-2563EB?style=for-the-badge)](#-les-extensions)
[![Extensions](https://img.shields.io/badge/Index-extensions%20FR-16A34A?style=for-the-badge)](https://raw.githubusercontent.com/anderson76389/collection-fr/repo/index.json)
[![Android](https://img.shields.io/badge/Plateforme-Android-404040?style=for-the-badge&logo=android&logoColor=white)](https://github.com/anderson76389/collection-fr/releases)

[📲 Installer dans Mihon](#-installer-le-dépôt-dans-mihon) · [📖 Extensions](#-les-extensions) · [⚙️ Compilation](#-compiler-et-publier) · [🔎 Vérifications](#-suivi-des-correctifs-et-limitations)

</div>

---

## 🔗 Le lien essentiel : dépôt Mihon

> [!IMPORTANT]
> **Adresse officielle de ce dépôt personnel, à ajouter dans Mihon :**
>
> **https://raw.githubusercontent.com/anderson76389/collection-fr/repo/repo.json**
>
> [**📋 Ouvrir le fichier repo.json**](https://raw.githubusercontent.com/anderson76389/collection-fr/repo/repo.json)

~~~text
https://raw.githubusercontent.com/anderson76389/collection-fr/repo/repo.json
~~~

Le fichier est hébergé sur la branche **`repo`** et référence l'index des extensions publiées. Il faut conserver **cette URL exacte** : ce n'est ni le lien de la branche `main`, ni celui d'un APK individuel.

## 📲 Installer le dépôt dans Mihon

1. Ouvre **Mihon** sur ton téléphone Android.
2. Va dans **Parcourir → Extensions**, puis ouvre la gestion des **dépôts d'extensions** (le nom du menu peut varier selon ta version).
3. Ajoute l'URL `repo.json` affichée ci-dessus.
4. Retourne dans les extensions, actualise la liste, puis installe uniquement les sources qui t'intéressent.
5. Vérifie les avertissements de contenu et de confiance avant de procéder à l'installation d'APK.

> [!TIP]
> **Le dépôt n'est pas une application Android.** Il fournit un index que Mihon utilise pour afficher les extensions disponibles. Les APK sont publiés séparément dans les [Releases GitHub](https://github.com/anderson76389/collection-fr/releases).

---

## ✨ Pourquoi Collection FR ?

| Fonctionnalité | Description |
|:--|:--|
| 🇫🇷 **Priorité au français** | Accès à des sources de mangas, manhwas et webtoons en français. |
| 🧩 **Extensions personnalisées** | Modules sélectionnés, adaptés et maintenus dans une copie indépendante du code source. |
| 🌍 **Multilingue lorsque nécessaire** | Certaines extensions proposent plusieurs langues ou une version `all` en plus du français. |
| 📦 **APK et index propres au dépôt** | Publication des fichiers installables et génération d'un index Mihon dédié. |
| 🛠️ **Évolutions suivies** | Développement, correctifs et rapports de vérification conservés dans GitHub. |
| 🔐 **Signature indépendante** | Les APK compilés sont signés avec la clé de publication propre à Collection FR. |

## 📖 Les extensions

L'[index publié sur la branche `repo`](https://raw.githubusercontent.com/anderson76389/collection-fr/repo/index.json) répertorie les 29 extensions actuellement publiées. La liste peut évoluer au fil des publications.

<details open>
<summary><strong>🇫🇷 Sources françaises et orientées lecture en français</strong></summary>

**Mangas et scans**

`AnimeSama` · `Astral-Manga` · `BDplus` · `Scan-Manga` · `Scan Reader` · `Scan VF` · `Manga-Scantrad` · `Mangas-Origines.fr`

**Manhwas, webtoons et autres catalogues**

`Webtoons.com` · `Solaris Scans` · `Manga Ball` · `SayManhwa` · `Blossom Scans` · `Pantheon Scan` · `Poseidon Scans` · `Raijin Scans` · `Rimu Scans` · `Dassou Scan`

</details>

<details>
<summary><strong>🌍 Extensions multilingues et autres sources publiées</strong></summary>

`Asura Scans`

L'index peut inclure des sources classées `all` ainsi que d'autres extensions réservées à un public adulte. Certaines entrées portent un avertissement `MIXED` ou `NSFW` : respecte l'âge requis et vérifie les informations de chaque extension avant installation. **Collection FR ne garantit pas que tous les résultats soient disponibles en français.**

</details>

> [!NOTE]
> Une extension présente dans l'index ne signifie pas que **toutes** ses fonctions marchent en permanence. Les sites peuvent changer d'adresse, imposer un CAPTCHA, limiter leur accès ou modifier leurs lecteurs. Les résultats de compilation ne constituent pas une validation complète dans Mihon.

## 🎨 Logos des extensions

Les 29 logos publiés sont stockés localement dans `assets/source-logos/` en PNG 512 × 512, sans dépendance aux sites référencés au moment de l'affichage. Les logos sont maintenant figés dans ce dépôt : chaque changement d'image est manuel, auditable et contrôlé par le script `.github/scripts/verify_catalog_integrity.py`. Le workflow de publication ne consulte plus les sites pour remplacer les images. En l'absence d'original net, un agrandissement de qualité est utilisé ; **il ne restitue pas les détails qui n'existent pas dans la source**. Le rapport `assets/source-logos/logo-audit.json` précise le traitement appliqué à chaque icône.

## 🏗️ Organisation du dépôt

Ce dépôt sépare le **code source** et les **fichiers distribués à Mihon**.

| Emplacement | Rôle |
|:--|:--|
| [`main`](https://github.com/anderson76389/collection-fr/tree/main) | Code des extensions, scripts et configuration de compilation |
| [`src/fr/`](src/fr) | Extensions francophones |
| [`src/all/`](src/all) | Extensions multilingues |
| [`lib-multisrc/`](lib-multisrc) | Bibliothèques partagées entre plusieurs sources |
| [`assets/source-logos/`](assets/source-logos) | Éléments graphiques de certaines sources |
| [`.github/workflows/`](.github/workflows) | Automatisation des vérifications et publications |
| [`repo`](https://github.com/anderson76389/collection-fr/tree/repo) | Branche utilisée pour l'index Mihon |
| [**Releases**](https://github.com/anderson76389/collection-fr/releases) | APK distribués et autres fichiers générés |

Le code source de Collection FR est issu d'une copie de [Keiyoushi / extensions-source](https://github.com/keiyoushi/extensions-source) au commit `60bc15ec9c13b3a4302bc54ca7b9fa892fdae726` (29 septembre 2026). Ce dépôt est maintenu séparément ; son origine et les licences applicables restent attribuées.

Les deux versions exactes de l’API de compilation sont [conservées dans ce dépôt](vendor/extensions-lib), avec leurs sources et licences. Gradle les lit exclusivement depuis cette copie locale : la compilation ne dépend plus du téléchargement de `keiyoushi/extensions-lib`. Les autres outils et bibliothèques externes restent nécessaires.

---

### Bibliothèques conservées et nettoyage

Les modules `lib-multisrc/pam`, `lib/ece` et `lib/secretstream` ont été retirés après vérification des dépendances Gradle des 29 extensions. Les thèmes utilisés (`iken`, `madara`, `mangathemesia`, `mmrcms`, `origines`, `scanreader`) et les bibliothèques nécessaires (`i18n`, `textinterceptor`) restent conservés. Les tests GitHub Actions valident le graph de compilation après ce nettoyage.

## ⚙️ Compiler et publier

Le workflow [**Build and publish personal extensions**](.github/workflows/build-and-publish.yml) compile les modules sélectionnés, signe les APK, prépare les fichiers publiés et actualise l'index sur la branche `repo`.

### 🔑 Configuration de la signature Android

Si tu veux recompiler et publier toi-même les extensions, crée une clé Android **locale** :

~~~sh
keytool -genkeypair -v -keystore collection-fr.jks -alias collection-fr -keyalg RSA -keysize 2048 -validity 10000
~~~

Encode le keystore en Base64 :

<details>
<summary><strong>🐧 Linux</strong></summary>

~~~sh
base64 -w0 collection-fr.jks
~~~

</details>

<details>
<summary><strong>🪟 Windows PowerShell</strong></summary>

~~~powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes("collection-fr.jks"))
~~~

</details>

Dans **Settings → Secrets and variables → Actions**, configure les quatre secrets :

| Nom | Valeur |
|:--|:--|
| `SIGNING_KEY` | Contenu Base64 de `collection-fr.jks` |
| `ALIAS` | Alias défini lors de la création de la clé |
| `KEY_STORE_PASSWORD` | Mot de passe du keystore |
| `KEY_PASSWORD` | Mot de passe de la clé de signature |

Lance ensuite **Actions → Build and publish personal extensions → Run workflow**.

> [!CAUTION]
> **Ne commite jamais le fichier `.jks` et ne partage aucun secret.** Les APK signés avec une clé différente de celle d'une extension déjà installée ne peuvent pas automatiquement remplacer celle-ci sous Android : il peut être nécessaire de désinstaller l'ancienne version. Assure-toi de protéger les données de lecture avant toute migration.

## 🛡️ Sauvegarde, signature et entretien

Le dépôt **ne publie plus les logos à partir d'Internet pendant les compilations**. Le contrôle `.github/scripts/verify_catalog_integrity.py` vérifie les 29 modules et leurs images PNG (512 × 512 pour Mihon, cinq tailles Android). La publication vérifie aussi que la clé de signature, les identifiants des sources et les codes de version ne régressent pas.

**Sauvegarde hors ligne Windows (PowerShell 5.1)** : installer Git et [GitHub CLI](https://cli.github.com/), puis lancer :

~~~powershell
.\scripts\backup-collection-fr.ps1 -Destination "E:\Sauvegardes\CollectionFR-2026"
~~~

Le dossier généré contient un **bundle Git avec l'historique et les deux branches**, un miroir, l'index Mihon, tous les APK/JAR actuellement référencés et un inventaire SHA-256. Vérifier ensuite les fichiers (notamment après une copie sur un autre disque) :

~~~powershell
.\scripts\verify-collection-fr-backup.ps1 -BackupDirectory "E:\Sauvegardes\CollectionFR-2026"
~~~

 **Le keystore de signature n'est jamais récupérable depuis GitHub Actions : conserver soi-même une copie du .jks et des mots de passe dans un coffre chiffré hors dépôt.** Prévoir au moins deux sauvegardes sur des supports indépendants.

La maintenance des Releases/Actions se fait via [**Safe history and release maintenance**](.github/workflows/maintenance.yml). Elle vérifie les 58 APK/JAR du catalogue actif et les 58 fichiers conservés de la sauvegarde de référence avant de classer les anciennes Releases comme préversions. La maintenance générale ne supprime aucune Release ni aucun tag. Seuls les APK/JAR des sources explicitement retirées définitivement peuvent être supprimés par le script de retrait dédié. Les quatre premières et quatre dernières Releases, les références actives et la référence de mise à jour Android sont conservées. Les exécutions manuelles sont en **simulation par défaut**. Le nettoyage des anciens runs Actions est facultatif et nécessite une exécution manuelle avec `dry_run=false` et `prune_actions=true` ; il conserve au moins les 200 derniers runs, tous ceux de moins de 60 jours, les runs actifs, les derniers résultats par workflow et les runs des Releases protégées.

L'historique des commits Git et les tags ne sont jamais réécrits par cette maintenance.

**Test des mises à jour Android et archive de récupération :** lancer [Verify Android updates and prepare offline backup](.github/workflows/backup-and-upgrade-check.yml) depuis **Actions → Run workflow**. Ce workflow :
- compare les 29 packages entre une précédente Release et la publication courante ; vérifie les APK réellement signés, les identifiants de sources, les versions, puis installe chaque ancien APK et son successeur par-dessus sur un émulateur Android ;
- produit une archive `collection-fr-offline-*.tar.gz` comprenant **toutes les branches et l'historique Git sous forme de bundle**, les fichiers `repo.json`/`index.json`, les APK et JAR référencés, un manifeste et les SHA-256 ;
- fournit deux téléchargements dans les **Artifacts** de l'exécution GitHub Actions (conservation temporaire : 30 jours).

**Important :** télécharger cette archive et la copier sur son propre PC, disque externe ou cloud chiffré est nécessaire pour que la sauvegarde soit réellement **hors GitHub**. Je ne peux pas sauvegarder automatiquement ta clé personnelle .jks : conserve-la toi-même, avec son alias et ses mots de passe, **séparément sous chiffrement**. Les vérifications de mise à jour ne lisent pas la bibliothèque privée Mihon ; il faut encore tester une mise à jour sur ton appareil en conservant tes mangas et tes favoris.


## 🔎 Suivi des correctifs et limitations

Le dépôt contient des rapports de tests et de nettoyage, notamment :

- [🔬 Audit des lecteurs Android — 4–5 octobre 2026](docs/reader-audit-2026-10-05.md) : vérifications du comportement de lecture, contraintes de CAPTCHA et diagnostic réseau.
- [🧪 Audit des sources — 29 septembre 2026](docs/source-audit-2026-09-29.md) : tests ciblés et suivi de plusieurs dysfonctionnements.
- [🧹 Nettoyage des sources et langues — 5 octobre 2026](docs/languages-and-cleanup-2026-10-05.md) : explications sur les changements de sélection et de langue.

**Points de vigilance :** Scan-Manga a connu des erreurs de chargement ou de lecture, et certains sites bloquent les accès automatisés avec des réponses HTTP 403. Une erreur dans un robot de test ne prouve pas à elle seule que la source est définitivement hors service.

Des sources ont été retirées ou remplacées au cours du projet. **L'index publié sur la branche `repo` fait foi** pour les APK actuellement proposés dans Mihon ; il peut différer des fichiers de référence conservés sur `main`.

---

## ⚖️ À propos et crédits

Collection FR est un **dépôt personnel et indépendant**, non officiel et non affilié à l'équipe Mihon ni aux plateformes référencées.

Le code repose en partie sur l'écosystème [Keiyoushi](https://github.com/keiyoushi/extensions-source) et sur des bibliothèques tierces. Consulte [LICENSE](LICENSE), les mentions de licence des fichiers concernés et les règles de contribution avant toute redistribution ou modification.

Les extensions facilitent l'accès à des sites externes, mais **n'hébergent pas elles-mêmes les mangas ou webtoons**. Les disponibilités, les droits et les conditions d'utilisation restent propres à chaque service.

---

<div align="center">

### 📲 Prêt à ajouter Collection FR ?

**[Ajouter l'adresse du dépôt à Mihon](https://raw.githubusercontent.com/anderson76389/collection-fr/repo/repo.json)**

`https://raw.githubusercontent.com/anderson76389/collection-fr/repo/repo.json`

*Un dépôt personnalisé pour retrouver tes lectures, tes sources et tes extensions au même endroit.*

[⬆️ Retour en haut](#-collection-fr)

</div>

### Audit complet des sources publiées

Le workflow **Full published source audit** teste chaque extension du catalogue dans Mihon sur émulateur Android, par petits groupes et sur un index publié fixé au début de l'exécution. Il ne dispose pas des secrets de signature et ne modifie ni le catalogue ni les releases. Les échecs de connexion, les résultats vides, l'absence de chapitre et les erreurs du lecteur sont distingués ; un lecteur ouvert n'est pas une preuve que ses images sont lisibles. Aucun retrait de source n'est automatisé sur la base de cet audit. Les documents datés dans `docs/` restent des observations historiques et non une liste des sources actuelles.

La suppression d'anciennes APK/JAR vise uniquement les noms explicitement autorisés dans `.github/scripts/purge_retired_assets.py`. Les fichiers des 29 extensions conservées, les identifiants de sources, la signature et les fichiers de la sauvegarde de référence sont protégés. Les anciens commits et tags ne sont pas réécrits.
