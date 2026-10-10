# Machete de operaciones (VPS)

Resumen de una página para operar a mano. Cada comando sale de
[`deploy/README.md`](../deploy/README.md) (abreviado **README**) o de
[`docs/runbook-h2-to-postgres.md`](runbook-h2-to-postgres.md) (abreviado **runbook**);
ante cualquier duda, manda la sección enlazada.

| Qué | Dónde está |
|---|---|
| Demo (`mis-finanzas-demo`) | `deploy/demo/compose.yml`, `127.0.0.1:9200`, https://demo.finanzas.omnigestion.app |
| Producción (`mis-finanzas-prod`, base `mis-finanzas-prod-db`) | `deploy/prod/compose.yml`, `127.0.0.1:9201`, https://finanzas.omnigestion.app |
| Checkout del repo | `/opt/mis-finanzas` |
| Script de despliegue | `/opt/mis-finanzas-deploy/deploy.sh` (log: `/var/log/mis-finanzas-deploy/deploy.log`) |
| Backups | `/var/backups/mis-finanzas` |

## Reglas de oro

- **Nunca** `docker compose down -v`.
- **Nunca** `docker volume prune` (ni `docker system prune --volumes`) mientras esté abierta la ventana de rollback: borraría el volumen H2 antiguo, la única vuelta atrás ([README 14.7](../deploy/README.md#147-rollback), [runbook paso 9](runbook-h2-to-postgres.md#9-leave-the-old-data-alone)).
- **Nunca** `docker compose` sobre `deploy/prod` antes del cutover ([README 14](../deploy/README.md#14-production-cutover-to-the-multi-user-instance)).
- **Nunca** pegar secretos (`.env`, claves, tokens, el log de errores de nginx) en chats, issues, PRs ni capturas.

## Conectarse y actualizar el checkout

```bash
ssh administrator@<vps>
cd /opt/mis-finanzas
git fetch origin
git checkout main
git pull --ff-only
git log --oneline -1
```

Los despliegues **no** hacen `git pull`: hay que hacerlo a mano cuando un merge cambie
`deploy/demo/compose.yml` o `deploy/vps/deploy.sh` ([README 12.1](../deploy/README.md#121-switch-the-vps-checkout-to-main)).

## Reinstalar deploy.sh (tras cambiarlo en `main`)

```bash
sudo install -o root -g root -m 755 /opt/mis-finanzas/deploy/vps/deploy.sh /opt/mis-finanzas-deploy/deploy.sh
ls -l /opt/mis-finanzas-deploy/deploy.sh       # -rwxr-xr-x root root
```

[README 12.3](../deploy/README.md#123-install-the-deploy-script-root-owned)

## Logs, salud y reinicio

```bash
# Logs (nombres de contenedor según los compose)
docker compose -f /opt/mis-finanzas/deploy/demo/compose.yml logs -f --tail=100   # demo
docker logs mis-finanzas-demo                                                    # demo, por nombre
docker logs mis-finanzas-prod                                                    # producción

# Salud (desde el VPS)
curl -fsS http://127.0.0.1:9200/actuator/health; echo   # demo: {"status":"UP"}
curl -fsS http://127.0.0.1:9201/actuator/health         # prod: {"status":"UP"}

# Último despliegue
sudo tail -n 50 /var/log/mis-finanzas-deploy/deploy.log
sudo cat /var/lib/mis-finanzas-deploy/dev.tag           # tag desplegado en la demo

# Reiniciar la app de producción (conserva la base)
cd /opt/mis-finanzas
docker compose -f deploy/prod/compose.yml stop app
docker compose -f deploy/prod/compose.yml start app
```

Reiniciar la demo la vuelve a sembrar con datos nuevos; es lo esperado.
Fuentes: [README 8](../deploy/README.md#8-verify), [README 12.8](../deploy/README.md#128-first-run-and-checks),
[runbook paso 4](runbook-h2-to-postgres.md#4-start-the-new-stack-on-an-empty-postgresql),
[runbook, restaurar backup](runbook-h2-to-postgres.md#restore-a-postgresql-backup).

## Pipeline de GitHub fallido

- Web: pestaña **Actions** → la ejecución fallida → **Re-run failed jobs**.
- CLI (en tu PC): `gh run rerun <id> --failed`
- Si la demo quedó con una imagen vieja: comparar `dev.tag` con el último commit de `main` y relanzar el job "Deploy dev (demo)" de la ejecución más nueva ([README 12.11](../deploy/README.md#1211-known-limitations)).
- Desplegar prod a mano: `gh workflow run deploy-prod.yml -R mcanavari43/mis-finanzas -f image_tag=sha-abc1234` ([README 12.9](../deploy/README.md#129-deploy-to-prod)).

## Demo: actualizar y volver atrás a mano

```bash
# Actualizar desde el código (README 9)
cd /opt/mis-finanzas
IMG=ghcr.io/mcanavari43/mis-finanzas
docker tag "$IMG:local" "$IMG:local-previous"
git tag -f demo-previous
git fetch && git checkout "$DEPLOY_BRANCH" && git pull --ff-only
IMAGE_TAG=local docker compose -f deploy/demo/compose.yml up -d --build
docker compose -f deploy/demo/compose.yml ps               # esperar "healthy"

# Volver a una imagen de CI anterior (README 10)
IMAGE_TAG=sha-<previous> docker compose -f deploy/demo/compose.yml up -d --no-build --pull never

# Volver a la imagen previa tras un build manual (README 10)
docker tag "$IMG:local-previous" "$IMG:local"
IMAGE_TAG=local docker compose -f deploy/demo/compose.yml up -d --no-build
```

[README 9](../deploy/README.md#9-update-manual-fallback), [README 10](../deploy/README.md#10-roll-back).
El rollback de producción está en [README 14.7](../deploy/README.md#147-rollback).

## nginx

```bash
sudo nginx -t && sudo systemctl reload nginx
```

Si `nginx -t` falla, no recargar: restaurar la copia de seguridad del vhost.
Las cabeceras de seguridad las envía la app; nginx solo añade `Permissions-Policy`
([README 8.1](../deploy/README.md#81-apply-the-single-owner-headers-to-the-running-demo)).

## Backups

```bash
sudo /opt/mis-finanzas-deploy/backup-postgres.sh        # ejecutar uno ahora
sudo ls -l /var/backups/mis-finanzas                    # listar
sudo find /var/backups/mis-finanzas -name 'finanzas-*.dump' -mmin -1560 | grep -q .   # exit 1 = el último tiene más de 26 h
```

[README 14.6](../deploy/README.md#146-backups); restaurar: [runbook](runbook-h2-to-postgres.md#restore-a-postgresql-backup).

## Smoke check

```bash
cd /opt/mis-finanzas   # o cualquier checkout del repo
deploy/vps/smoke-check.sh prod https://finanzas.omnigestion.app
deploy/vps/smoke-check.sh demo https://demo.finanzas.omnigestion.app
```

En el VPS también sirve contra el contenedor directo (`prod http://127.0.0.1:9201`; se saltan
las comprobaciones de nginx). [README 14.5](../deploy/README.md#145-smoke-check)
