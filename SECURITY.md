# Sécurité de Collection FR

Les APK et JAR publics et l'index Mihon doivent rester disponibles. Ne jamais modifier les identifiants de sources conservées ou la clé de signature pour une simple opération de maintenance. Les sources retirées définitivement sont exclues par une liste de refus explicite ; leur suppression ne doit affecter aucun autre fichier publié.

## Secrets et publication

- Ne jamais commiter le keystore Android, son encodage Base64 ou ses mots de passe. Conserver deux sauvegardes chiffrées hors GitHub.
- Les Actions sont référencées par SHA de commit ; les mises à jour proposées par Dependabot doivent être vérifiées avant fusion.
- Le contrôle automatique examine les fichiers suivis pour certains formats de secrets et les références d'Actions non épinglées. Il ne garantit pas l'absence de secrets dans les commits historiques.
- Signaler une fuite éventuelle en privé, révoquer ou renouveler le secret concerné et ne pas recopier sa valeur dans une issue publique. Ne pas renouveler la clé de signature Android sans plan de migration.

## Réglages GitHub à vérifier par le propriétaire

- Activer l'authentification à deux facteurs, idéalement avec une passkey.
- Protéger les branches main et repo contre les suppressions et les force-push. Préserver l'autorisation de publication de GitHub Actions sur repo ; vérifier une publication de test avant d'imposer une règle bloquant les mises à jour.
- Limiter les collaborateurs et applications GitHub aux accès nécessaires.
- Dans Actions, utiliser les permissions de lecture par défaut. Les workflows de publication et de maintenance déclarent explicitement leurs permissions nécessaires.
- Activer la détection de secrets et la protection des pushes ainsi que les alertes Dependabot lorsque ces options sont disponibles.

## Retirer une source

La liste des extensions actives et retirées se trouve uniquement dans `.github/scripts/catalogue.py`. Pour retirer une source :

1. Supprimer son dossier dans `src/`, son logo et son entrée dans `assets/source-logos/logo-audit.json`.
2. Dans `catalogue.py`, déplacer son nom de `EXPECTED_MODULES` vers `RETIRED_SLUGS` et ajouter ses identifiants à `RETIRED_SOURCE_IDS`.

Après la fusion, la publication retire la source de l'index et supprime définitivement ses APK et JAR des Releases. Une application déjà installée reste sur le téléphone jusqu'à sa désinstallation manuelle.

## Maintenance

La maintenance conserve les quatre Releases les plus récentes, dont l'index actif et une version de secours compatible. Les Releases plus anciennes et leurs URL sont supprimées, ainsi que les anciens journaux Actions. Elle s'arrête sans rien supprimer si le catalogue ne correspond pas à `catalogue.py`. Ne pas réécrire l'historique Git à des fins d'entretien ordinaire.

GitHub suspend les tâches planifiées d'un dépôt public après 60 jours sans activité. Dans ce cas, réactiver la sauvegarde hebdomadaire et le contrôle mensuel depuis l'onglet Actions. Les sauvegardes Actions expirent après 35 jours : en télécharger une régulièrement.
