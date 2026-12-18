# Jenkins

> **지금은 쓰지 않는다.** 2026-11-25 리포를 GitHub로 옮겼고(지금은 `KETIT-team/ketit`) CI는 GitHub Actions(`.github/workflows/ci.yml`)다. 배포 서버가 내려가 있어 이 문서는 서버를 다시 세울 때의 기록으로 남긴다. 아래의 GitLab·MR 설명은 이관 전 기준이다.

앱 스택(`deploy/docker-compose.yml`)과 분리해서 띄운다. 앱 배포가 CI를 재시작하면 안 되고,
CI를 손보다가 앱이 내려가도 안 된다.

## 기동

```bash
# 최초 1회: 토큰 생성
mkdir -p ~/jenkins && cd ~/jenkins
printf 'JENKINS_NOTIFY_TOKEN=%s\n' "$(openssl rand -hex 16)" > .env && chmod 600 .env

# 이 디렉터리의 docker-compose.yml을 ~/jenkins/에 두고
cd ~/jenkins && docker compose up -d
```

Jenkins 홈은 `/home/ubuntu/jenkins-data`를 마운트한다. job 설정·빌드 기록·플러그인·자격증명이
전부 거기 있으므로 컨테이너를 지웠다 다시 만들어도 유지된다.

## GitLab 웹훅

푸시가 들어오면 GitLab이 Jenkins에 알리고, Jenkins가 각 job의 브랜치를 확인해 **변경이 있는
job만** 빌드한다. 폴링 주기를 기다리지 않으므로 머지 직후 배포가 시작된다.

GitLab 프로젝트 → Settings → Webhooks → Push events 하나만 체크하고 URL은 다음 꼴이다.

```
http://<서버>:8080/git/notifyCommit?url=<리포 git URL>&token=<JENKINS_NOTIFY_TOKEN>
```

`url=` 값은 job의 SCM 설정에 적힌 리포 주소와 문자 하나까지 같아야 한다. 다르면 Jenkins가
해당 job을 찾지 못하고 조용히 아무것도 하지 않는다.

`token`이 없으면 git 플러그인 5.x가 401로 막는다. 이 토큰은 `JAVA_OPTS`의
`hudson.plugins.git.GitStatus.NOTIFY_COMMIT_ACCESS_TOKEN`으로 들어간다.

### 왜 `/build?token=`을 쓰지 않았나

job의 "Trigger builds remotely" 토큰으로도 부를 수 있지만 그 경로는 POST라 CSRF 크럼을
요구해서 웹훅으로는 403이 난다. 그리고 변경 여부와 무관하게 무조건 빌드해서, 브랜치 필터를
따로 걸지 않으면 feature 브랜치 푸시마다 배포 빌드가 돈다.

## 폴링은 안전망으로 남긴다

두 job의 Poll SCM을 끄지 않고 `H/30 * * * *`로 둔다. 웹훅은 조용히 실패한다 — GitLab이
5xx를 받고 훅을 비활성화해도 아무도 모른다. 평소엔 웹훅이 먼저 잡고, 놓친 것만 30분 안에
폴링이 주워담는다.

## 남은 위험

`8080`이 방화벽에서 Anywhere로 열려 있어 Jenkins 로그인 화면이 평문 HTTP로 인터넷에 노출돼
있다. 리버스 프록시(HTTPS) 뒤로 넣고 8080을 닫는 것이 맞다. 별도 과제로 둔다.

그때까지 앱은 `Strict-Transport-Security` 헤더를 보내지 않는다(`SecurityConfig`). 이 헤더는 포트와 상관없이
도메인 전체에 걸려서, 서비스를 다녀간 브라우저가 1년 동안 `http://<서버>:8080`에 들어가지 못한다. Jenkins를
HTTPS 뒤로 옮긴 다음 켠다.
