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

## Maintenance

Conserver le catalogue actif, les versions de secours et toutes les URL historiques des Releases. La maintenance peut classer d'anciennes Releases comme préversions, mais ne supprime ni Releases ni fichiers des sources conservées. Le nettoyage d'anciens journaux Actions est manuel et désactivé par défaut. Ne pas réécrire l'historique Git à des fins d'entretien ordinaire.
