# Kubernetes manifests

學 `kubectl` 用的最小部署：一個 namespace、MariaDB、MinIO、模擬器（sim-runtime）、backend、frontend。
Prometheus / Grafana 這裡沒放（正式做法是裝 kube-prometheus-stack Helm chart）。

本機叢集任選一種：Docker Desktop 內建 Kubernetes、[kind](https://kind.sigs.k8s.io/)、k3d、minikube。

```bash
# 1. 建 image，並讓叢集看得到（kind 的例子；Docker Desktop 直接用本機 image）
docker compose build backend frontend sim-runtime-1
kind load docker-image arm-ops-platform-backend arm-ops-platform-frontend arm-ops-platform-sim-runtime

# 2. 密碼放 Secret（不要 commit 真的值）
kubectl apply -f deploy/k8s/namespace.yaml
kubectl -n arm-ops create secret generic arm-ops-secrets \
  --from-literal=DB_PASSWORD=change-me \
  --from-literal=DB_ROOT_PASSWORD=change-me-root \
  --from-literal=JWT_SECRET="$(openssl rand -base64 48)" \
  --from-literal=ADMIN_PASSWORD=admin123 \
  --from-literal=S3_ACCESS_KEY=armops \
  --from-literal=S3_SECRET_KEY=change-me-minio

# 3. 其餘一次套用
kubectl apply -k deploy/k8s

# 4. 觀察與連線
kubectl -n arm-ops get pods -w
kubectl -n arm-ops logs deploy/backend -f
kubectl -n arm-ops port-forward svc/frontend 8080:80     # http://localhost:8080
```

常用練習：`kubectl -n arm-ops rollout restart deploy/sim-runtime-1`（模擬器重啟，看後端自動把手臂重新載入）、
`kubectl -n arm-ops rollout restart deploy/backend`（看 readiness probe 與執行中任務被標成 FAILED）、
`kubectl -n arm-ops describe pod <name>`。
