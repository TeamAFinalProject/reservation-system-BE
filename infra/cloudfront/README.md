# 프론트엔드 배포

## API와 헬스 체크

브라우저가 같은 도메인의 `/api/*`를 호출해도 CloudFront가 전달하는 `Origin`과 ALB 뒤에서 Spring이 보는 호스트가 다를 수 있습니다. 배포 후 `terraform -chdir=infra/cloudfront output -raw frontend_origin`으로 주소를 확인합니다. 기존 배포에 출력이 없으면 CloudFront 콘솔에서 배포 도메인을 확인합니다.

운영 ECS tfvars의 `booking_cors_allowed_origins`에 확인한 HTTPS 주소를 경로와 끝 슬래시 없이 추가합니다. 현재 MVP 예시는 [ECS 입력 파일](../ecs/environments/mvp.tfvars.example)에 있습니다. 예시 파일 변경만으로 운영 값은 바뀌지 않습니다. ECS plan에서 Booking과 활성 Queue의 `CORS_ALLOWED_ORIGINS`를 확인하고 두 서비스의 새 태스크가 배포된 뒤 브라우저에서 양쪽 API 요청을 확인합니다.

`/actuator/health`는 캐시 없이 ALB로 전달합니다. 배포 후 CloudFront에서 HTTP 200과 함께 JSON 본문의 `status`가 `UP`인지 확인합니다. SPA HTML도 200을 반환할 수 있습니다.

## FE GitHub Actions와 IAM

`reservation-system-FE`의 `develop` 브랜치에서 OIDC로 배포 역할을 사용합니다. 저장소 변수 `AWS_ROLE_ARN`에는 Terraform 출력 `frontend_deploy_role_arn`을 설정합니다.

FE 워크플로는 배포 job에서 `BUCKET`을 설정합니다. 아래 명령을 Git Bash에서 직접 실행할 때는 먼저 [frontend.tf](frontend.tf)의 버킷 이름을 확인하고 같은 셸에서 설정합니다.

```bash
export BUCKET='teama-booking-mvp-frontend-109729968560'
```

1. `aws s3 sync dist/assets/ "s3://$BUCKET/assets/"`로 해시 번들을 먼저 올립니다. `ListBucket`은 `assets/*`에만 허용하므로 버킷 루트에 전체 dist를 sync하면 실패합니다.
2. `aws s3 cp dist/ "s3://$BUCKET/" --recursive --exclude 'assets/*' --exclude 'index.html'`로 나머지 정적 파일을 올립니다.
3. `aws s3 cp dist/index.html "s3://$BUCKET/index.html" --cache-control no-cache`로 진입점을 마지막에 교체하고 CloudFront의 `/`와 `/index.html`을 무효화합니다.

열려 있는 탭이 이전 번들을 요청할 수 있어 `--delete`를 사용하지 않으며 배포 역할에 `DeleteObject`를 부여하지 않습니다.
