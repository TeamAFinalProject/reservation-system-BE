# Booking 및 Queue ECS 자동 배포

`develop` Push의 CI가 성공하면 ECR Push 워크플로가 그 CI에서 검증한 커밋을 체크아웃합니다. 수동 실행도 `develop`에서만 허용하며 같은 Gradle 검사를 먼저 실행합니다. 이미지 태그는 커밋 SHA, 실행 ID, 시도 번호로 구분하고 ECS에는 ECR이 반환한 digest를 전달합니다. `workflow_run`을 수신하려면 워크플로가 저장소 기본 브랜치에 있어야 합니다.

## 활성화

1. Terraform PR #10과 별도로 리뷰하는 ECS 리비전 소유권 인계 변경을 반영합니다. 승인된 S3 State를 사용해 ECS가 준비되면 `teama-booking-mvp` 서비스의 가동 조건과 기본 Task Definition을 검토합니다.
2. GitHub 환경 `ecs-mvp`를 생성하고 배포 브랜치를 `develop`으로 제한합니다. 필요한 경우 환경 승인자를 설정합니다. 이 환경에서만 사용할 CD용 OIDC 역할을 승인받습니다.
3. 기존 `AWS_REGION=ap-northeast-2`, `AWS_ROLE_ARN`은 ECR 작업에서 사용합니다. 별도 CD 역할의 ARN을 저장소 또는 `ecs-mvp` 환경의 `ECS_DEPLOY_ROLE_ARN` 변수에 설정합니다.
4. 서비스가 `ACTIVE` 상태이고 Terraform이 `DeploymentOwner=github-actions` 태그를 설정했으며 `desiredCount > 0`임을 확인한 뒤 저장소 변수 `ECS_DEPLOY_ENABLED=true`로 활성화합니다. 변수가 없거나 값이 다르면 ECR Push까지 진행합니다. 활성화 후 대상 서비스나 조건이 누락되면 CD가 리비전 등록 전에 실패합니다.
5. 다음 `develop` CI 성공 또는 `ECR Push` 수동 실행으로 검증합니다. CD는 서비스가 가리키는 Task Definition에서 `booking` 이미지 digest만 바꾸고, 새 리비전이 PRIMARY 및 COMPLETED 상태이고 실행 태스크 수가 desired count와 일치할 때 성공합니다. ECS 롤백으로 이전 리비전이 안정화되면 해당 실행은 실패로 표시됩니다.

GitHub Actions는 배포를 직렬화하고 `queue: max`로 대기 중인 배포를 최대 100개까지 보존합니다. 이전 커밋의 이미지 빌드가 늦게 끝나도 이미 대기 중인 최신 배포를 교체하지 않습니다. 각 배포는 실행 시 `develop`의 최신 커밋을 확인합니다. Terraform은 네트워크, 서비스 및 초기 Task Definition을 관리하고, 서비스의 활성 `task_definition`은 `ignore_changes` 대상으로 둡니다. Terraform의 기준 리비전은 `skip_destroy`로 보존합니다. CPU, 역할, 시크릿 등을 변경할 때는 CD를 중지한 상태에서 새 기준 리비전을 서비스에 반영한 뒤 CD를 재개합니다. 런타임 헬스와 업무 API 검증은 실제 서비스 환경에서 별도로 수행합니다.

## 유지보수 중 배포 중지

1. 저장소 변수 `ECS_DEPLOY_ENABLED`를 `false`로 설정합니다. 이미 대기열에 들어간 작업은 자동으로 취소되지 않습니다.
2. GitHub Actions의 **ECR Push**에서 아직 대기 중이거나 환경 승인을 기다리는 ECS 배포가 포함된 실행을 취소합니다. 이미 ECS 갱신을 시작한 실행은 완료될 때까지 기다립니다. 실행을 취소했더라도 AWS에서 이미 시작된 롤아웃은 계속될 수 있으므로 ECS 서비스가 안정 상태인지 확인합니다.
3. 대기·승인 대기·진행 중인 ECS 배포가 모두 정리된 뒤 Terraform 서비스 업데이트나 수동 배포를 진행합니다. 변경한 기준 리비전과 서비스 상태를 확인한 뒤 CD를 다시 켭니다.

## AWS OIDC 역할

기존 ECR 역할은 이미 승인된 저장소·`develop` 신뢰를 사용합니다. ECR 로그인에는 `ecr:GetAuthorizationToken`의 `Resource: "*"`, Booking 저장소에는 업로드 작업과 `ecr:BatchGetImage`를 사용합니다. 기존 역할의 Booking 저장소 정책에 두 권한이 포함되어 있습니다.

별도 ECS 역할의 신뢰 조건은 아래 값으로 제한합니다. Principal은 계정 `109729968560`의 GitHub OIDC provider `token.actions.githubusercontent.com`이며 허용 작업은 `sts:AssumeRoleWithWebIdentity`입니다.

| 조건 키 | StringEquals 값 |
| --- | --- |
| `token.actions.githubusercontent.com:aud` | `sts.amazonaws.com` |
| `token.actions.githubusercontent.com:sub` | `repo:TeamAFinalProject@355317629/reservation-system-BE@1453901890:environment:ecs-mvp` |

ECS 역할 권한 예시는 [ecs-cd-policy.example.json](ecs-cd-policy.example.json)에 있습니다. 새 태스크 역할을 도입할 때만 해당 역할의 정확한 ARN을 `iam:PassRole`에 추가합니다. Terraform State, Secrets Manager 원문, 네트워크 변경 권한은 ECS 배포 역할의 범위에서 제외합니다. [AWS ECS 권한 참조](https://docs.aws.amazon.com/service-authorization/latest/reference/list_ecs.html)

## Queue 자동 배포

Queue 배포는 동일한 `push-booking` Job이 반환한 `teama/booking` 이미지 digest와 검증된 Source SHA를 사용합니다. `ecs-mvp` 환경과 `develop` 배포 제한을 공유하고 Queue 전용 동시성 그룹을 사용합니다.

1. [Queue 역할 전환 절차](../infra/ecs/README.md#queue-등록과-역할-전환)를 완료하고 서비스 안정화, Worker 인계와 라우팅을 확인합니다.
2. 승인된 CD Role ARN을 `ECS_QUEUE_DEPLOY_ROLE_ARN`에 설정합니다. 기존 Booking Role을 재사용하려면 실제 신뢰 조건과 다음 권한의 유효 범위를 확인합니다. 기존 정책 예시는 Booking 범위로 제한되어 있습니다.
3. `queue.enable_github_actions_deploy=true`가 소유권 태그를 설정하고 활성 Queue 리비전이 `prod,queue`와 `QUEUE_SCHEDULER_ENABLED=true`를 사용하는지 확인합니다. 그 뒤 저장소 변수 `ECS_QUEUE_DEPLOY_ENABLED=true`를 설정합니다.
4. 런타임 전환이나 롤백 전에는 `ECS_DEPLOY_ENABLED`와 `ECS_QUEUE_DEPLOY_ENABLED`를 모두 끄고 대기·실행 중인 배포 및 이미 시작된 ECS 롤아웃을 정리합니다.

| 작업 | Queue 배포 권한 범위 |
| --- | --- |
| `ecs:DescribeServices`, `ecs:UpdateService` | `arn:aws:ecs:ap-northeast-2:109729968560:service/teama-booking-mvp/teama-queue-mvp`. Update는 `DeploymentOwner=github-actions`와 Queue family 조건으로 제한합니다. |
| `ecs:RegisterTaskDefinition` | `arn:aws:ecs:ap-northeast-2:109729968560:task-definition/teama-queue-mvp:*`. 기존 Booking 예시처럼 Fargate 조건을 적용합니다. |
| `ecs:DescribeTaskDefinition` | AWS 권한 표에서 리소스 범위 지정을 지원하지 않으므로 `Resource: "*"`를 사용합니다. |
| `iam:PassRole` | 활성 Queue 정의의 정확한 Execution Role ARN과 Task Role ARN만 허용합니다. `iam:PassedToService=ecs-tasks.amazonaws.com`으로 제한합니다. |

실제 역할 정책과 변수는 운영 승인 후 설정합니다. [AWS ECS 권한 참조](https://docs.aws.amazon.com/service-authorization/latest/reference/list_ecs.html)
