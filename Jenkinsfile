// GETIT 배포 파이프라인. 손배포(S15P21B105-103)에서 검증한 명령을 그대로 옮긴 것이다.
//
// Jenkins는 컨테이너 안에서 돌지만 호스트의 docker socket과 docker CLI를 마운트받아
// 이미지 빌드와 기동을 호스트 데몬에서 한다. 그래서 경로 규칙이 하나 있다 —
// compose의 상대 볼륨 경로(./nginx.conf, ./web)는 docker 데몬이 해석하므로 배포
// 디렉터리가 컨테이너 안과 호스트에서 같은 경로여야 한다.
//
// Jenkins 컨테이너에 붙은 배포 경로 마운트는 /home/ubuntu/getit 하나뿐이다. 그래서 개발
// 환경 디렉터리도 그 아래(/home/ubuntu/getit/dev)에 둔다 — 형제 디렉터리로 빼면 컨테이너
// 안에서 그 경로가 없어서 mkdir이 컨테이너 로컬에만 만들어지고, 동기화한 파일이 호스트에
// 닿지 않은 채 배포가 조용히 옛 파일로 돌아간다. 컨테이너를 다시 만들지 않고 고치려면
// 경로를 마운트 안에 두는 쪽이 맞다. 두 환경은 compose 프로젝트 이름으로 갈리므로
// (-p deploy / -p getit-dev) 디렉터리가 중첩돼도 볼륨과 컨테이너는 섞이지 않는다.
//
// 브랜치가 환경을 정한다.
//   develop → 개발 환경(8081/8443)에 자동 배포
//   master  → 승인 대기 후 운영 환경(80/443)에 배포
//   그 외   → 테스트만 돌리고 배포하지 않는다
//
// 승인 단계를 운영에만 둔 이유는, 개발 환경에서 이미 같은 배포 절차가 한 번 돌아간 뒤이기
// 때문이다. 운영 배포는 새 절차가 아니라 검증된 것의 승격이다.
//
// (옛 주석) 테스트는 여기서 돌리지 않는다. Testcontainers가 테스트마다 MySQL을 띄우는데 socket
// 공유 방식에서는 주소가 어긋난다. 리포 규약대로 사람이 돌리고 MR 본문에 적는다
// (docs/conventions/git-convention.md).
/**
 * 지금 빌드의 브랜치 이름.
 *
 * Multibranch Pipeline은 BRANCH_NAME을 주지만 단일 Pipeline job은 GIT_BRANCH(origin/develop)만
 * 준다. 둘 다 받아서 접두어를 떼고 하나로 만든다 — 어느 job 형태로 돌려도 같은 분기가 된다.
 */
def branchName() {
    String name = env.BRANCH_NAME ?: (env.GIT_BRANCH ?: '')
    return name.replaceFirst(/^origin\//, '')
}

/**
 * Mattermost 알림.
 *
 * 아이디·비밀번호로 로그인해서 올린다. incoming webhook을 쓰지 않는 이유는 SSAFY
 * Mattermost에서 채널 통합 메뉴를 열 수 있다는 보장이 없기 때문이다. 대신 대가가 있다 —
 * Jenkins에 계정 비밀번호가 들어가고, 알림이 봇이 아니라 그 계정 이름으로 올라간다.
 * 비밀번호를 바꾸면 알림도 멈춘다. webhook을 쓸 수 있게 되면 이 함수만 갈아치운다.
 *
 * 채널 ID는 런타임에 이름으로 조회한다. 사람이 ID를 찾아 붙여 넣을 이유가 없다.
 *
 * 자격증명 'mattermost-account'(Username with password)가 없으면 조용히 건너뛴다. 알림이
 * 안 갔다고 배포를 실패로 뒤집을 이유는 없다 — 배포는 이미 끝났거나 이미 실패했다.
 *
 * text에 큰따옴표·역슬래시·줄바꿈을 넣지 않는다. JSON을 손으로 만들기 때문이다
 * (jq가 Jenkins 이미지에 있다는 보장이 없다).
 */
def notifyMattermost(String text) {
    try {
        withCredentials([usernamePassword(credentialsId: 'mattermost-account',
                                          usernameVariable: 'MM_USER',
                                          passwordVariable: 'MM_PASS')]) {
            withEnv(["MM_TEXT=${text}"]) {
                // 셔뱅이 첫 글자부터 있어야 한다. 있으면 Jenkins가 셸을 -xe로 돌리지 않으므로
                // 명령 echo가 사라진다 — 세션 토큰이 Authorization 헤더째 로그에 찍히던 것을
                // 막는다(S15P21B105-131). -e는 셔뱅에 직접 적어 기존 동작을 유지한다.
                // echo가 없으니 실패 지점은 아래 메시지들로만 구분된다.
                sh '''#!/bin/sh -e
                    # 로그인 토큰은 본문이 아니라 Token 응답 헤더로 온다.
                    token=$(curl -fsS -i -m 10 -X POST "${MM_SERVER}/api/v4/users/login" \\
                              -H "Content-Type: application/json" \\
                              -d "{\\"login_id\\":\\"${MM_USER}\\",\\"password\\":\\"${MM_PASS}\\"}" \\
                            | tr -d "\\r" | awk 'tolower($1) == "token:" { print $2 }')
                    test -n "$token" || { echo "Mattermost 로그인 실패"; exit 1; }

                    # 세션을 남기지 않는다. 빌드마다 쌓이면 계정 세션 목록이 지저분해진다.
                    trap 'curl -fsS -m 10 -X POST "${MM_SERVER}/api/v4/users/logout" -H "Authorization: Bearer $token" > /dev/null 2>&1 || true' EXIT

                    channel=$(curl -fsS -m 10 -H "Authorization: Bearer $token" \\
                                "${MM_SERVER}/api/v4/teams/name/${MM_TEAM}/channels/name/${MM_CHANNEL}" \\
                              | grep -o '"id":"[^"]*"' | head -1 | cut -d'"' -f4)
                    test -n "$channel" || { echo "채널을 찾지 못했다: ${MM_TEAM}/${MM_CHANNEL}"; exit 1; }

                    curl -fsS -m 10 -X POST "${MM_SERVER}/api/v4/posts" \\
                      -H "Authorization: Bearer $token" \\
                      -H "Content-Type: application/json" \\
                      -d "{\\"channel_id\\":\\"$channel\\",\\"message\\":\\"${MM_TEXT}\\"}" > /dev/null \\
                      || { echo "Mattermost 게시 실패"; exit 1; }
                '''
            }
        }
    } catch (err) {
        echo "Mattermost 알림을 건너뛴다: ${err.message}"
    }
}

pipeline {
    agent any

    options {
        timestamps()
        // 배포는 겹치면 안 된다. 두 빌드가 같은 compose 프로젝트를 동시에 바꾼다.
        // MR 빌드는 새 커밋이 오면 이전 빌드를 끊는다 — 곧 버려질 결과가 executor를 10분씩 잡고
        // 있으면 새 커밋의 빌드가 그 뒤에 줄을 선다(S15P21B105-302). develop·master는 끊지 않는다:
        // compose 기동 도중에 끊으면 환경이 반쯤 바뀐 채 남는다. CHANGE_ID는 MR 빌드에만 있다.
        disableConcurrentBuilds(abortPrevious: env.CHANGE_ID != null)
        // develop은 병합이 몰리면 2분 기다렸다가 그사이 들어온 병합을 한 빌드로 묶는다. MR 37개가
        // 연달아 병합되면 develop 빌드가 쉬지 않고 돌아 executor 하나를 계속 차지했다(S15P21B105-302).
        quietPeriod(env.BRANCH_NAME == 'develop' ? 120 : 0)
        buildDiscarder(logRotator(numToKeepStr: '20'))
        timeout(time: 30, unit: 'MINUTES')
    }

    environment {
        // 브랜치 → 환경. 알 수 없는 브랜치는 배포 대상이 아니다.
        TARGET_ENV = "${branchName() == 'master' ? 'prod' : branchName() == 'develop' ? 'dev' : 'none'}"
        ENV_FILE = "${branchName() == 'master' ? '.env' : '.env.dev'}"
        // 운영 프로젝트 이름이 'deploy'인 이유: 최초 손배포를 deploy 디렉터리에서 이름 없이
        // 올려서 compose가 디렉터리명을 프로젝트로 잡았고, DB·업로드 볼륨이 deploy_* 이름에
        // 묶여 있다. 이름을 바꾸면 compose가 빈 볼륨을 새로 만들어 운영 데이터가 사라진
        // 것처럼 보인다(실제로 한 번 겪었다). 그래서 기존 이름을 유지한다.
        COMPOSE_PROJECT = "${branchName() == 'master' ? 'deploy' : 'getit-dev'}"
        PUBLIC_URL = "${branchName() == 'master' ? 'https://j15b105.p.ssafy.io' : 'https://j15b105.p.ssafy.io:8443'}"
        // 배포 산출물도 환경별로 나눈다. 한 디렉터리를 공유하면 개발 배포가 운영 화면을 바꾼다.
        // 개발이 운영 디렉터리 밑에 있는 이유는 위 헤더 주석(Jenkins 마운트)에 있다.
        STACK_DIR = "${branchName() == 'master' ? '/home/ubuntu/getit' : '/home/ubuntu/getit/dev'}"
        // 컨테이너 이름 접두어. compose 프로젝트 이름과 다르다(위 주석 참고).
        STACK_NAME = "${branchName() == 'master' ? 'getit' : 'getit-dev'}"
        // 워크스페이스를 호스트 경로로 옮긴 값. 여기서 띄우는 node 컨테이너의 볼륨은
        // 데몬이 해석하므로 컨테이너 안의 경로(/var/jenkins_home/...)로는 마운트되지 않는다.
        WORKSPACE_ON_HOST = "${env.WORKSPACE.replace('/var/jenkins_home', '/home/ubuntu/jenkins-data')}"
        // 결제위젯 클라이언트 키. 토스 문서에 공개된 문서 상점 테스트 키다 — 우리 상점의
        // 위젯 키는 전자결제 신청(사업자등록번호) 후에만 나오고 학생 프로젝트는 대상이 아니다.
        // 공개 키이므로 비밀이 아니고 Credentials로 감출 이유도 없다. 자기 상점 키가 생기면
        // 여기만 바꾼다. 서버 쪽 짝은 deploy/.env의 GETIT_TOSS_WIDGET_SECRET_KEY다.
        TOSS_CLIENT_KEY = 'test_gck_docs_Ovk5rk1EwkEbP0W43n07xlzm'
        // 고객센터 이메일 문의 주소(프론트 VITE_SUPPORT_EMAIL). 화면에 그대로 보이는 주소라
        // 비밀이 아니다. 비우면 고객센터에 "이메일로 문의하기" 버튼이 나오지 않는다.
        SUPPORT_EMAIL = 'dyddyd134@naver.com'

        // Mattermost 알림 대상. 비밀이 아니므로 Credentials가 아니라 여기 둔다.
        // MM_TEAM·MM_CHANNEL은 화면에 보이는 한글 이름이 아니라 URL에 찍히는 이름이다
        // (https://<서버>/<팀>/channels/<채널> 의 그 두 조각).
        MM_SERVER = 'https://meeting.ssafy.com'
        MM_TEAM = 's15p20b1'
        MM_CHANNEL = 's15b105'
    }

    stages {
        // MR이 바꾼 쪽의 테스트만 돌린다(S15P21B105-302). 빌드 한 번이 9분이고 executor가 둘뿐이라
        // 안 바뀐 쪽 테스트까지 돌리면 develop 배포가 줄을 선다. 서버(4코어)에서 백엔드 테스트는
        // 혼자 돌면 344초, 프론트와 같이 돌면 약 510초였다 — 한쪽만 돌리면 그 경쟁도 없어진다.
        //   frontend/ (.md 제외) → 프론트, backend/ (.md 제외) → 백엔드,
        //   docs/·*.md만 → 둘 다 건너뜀, 그 밖(Jenkinsfile·deploy/ 등) → 둘 다 돈다.
        // MR 빌드에서만 판단하고 develop은 늘 둘 다 돈다. 세 점 diff는 갈라진 지점 이후의 MR 변경만
        // 본다 — 대상 브랜치와 합친 결과든 MR 원본이든 같다. 목록을 못 얻으면 둘 다 돈다.
        // develop은 마지막 성공 빌드 이후 바뀐 쪽만 테스트한다. 병합마다 전체를 다시 돌려 서버 시간의
        // 40%를 썼다(최근 3시간 develop 8건 88분, MR 14건 116분). 안 바뀐 쪽은 그 코드로 이미 통과했다.
        // 배포해야 하므로 테스트만 빼고 빌드(프론트 dist·백엔드 jar)는 늘 한다. 기준 커밋이 없으면 전체.
        stage('develop 변경 범위') {
            when { branch 'develop' }
            steps {
                script {
                    env.SKIP_FRONTEND_TESTS = 'false'
                    env.SKIP_BACKEND_TESTS = 'false'
                    def base = env.GIT_PREVIOUS_SUCCESSFUL_COMMIT
                    def files = []
                    if (base) {
                        try {
                            files = sh(returnStdout: true, script: "git diff --name-only ${base} HEAD")
                                    .trim().split('\n').findAll { it }
                        } catch (err) { base = null }
                    }
                    if (base) {
                        def code = files.findAll { !(it.startsWith('docs/') || it.endsWith('.md')) }
                        boolean other = code.any { !(it.startsWith('frontend/') || it.startsWith('backend/')) }
                        env.SKIP_FRONTEND_TESTS = (!other && !code.any { it.startsWith('frontend/') }).toString()
                        env.SKIP_BACKEND_TESTS = (!other && !code.any { it.startsWith('backend/') }).toString()
                    }
                    echo "develop 기준 ${base ?: '없음(전체)'} 이후 변경 ${files.size()}개 → 프론트 테스트 생략: ${env.SKIP_FRONTEND_TESTS}, 백엔드 테스트 생략: ${env.SKIP_BACKEND_TESTS}"
                }
            }
        }

        stage('변경 범위') {
            when { changeRequest() }
            steps {
                script {
                    // MR을 자기 커밋 그대로(HEAD) 테스트하므로 checkout은 대상 브랜치를 받아 오지 않는다.
                    // 비교 전에 매번 새로 받는다 — 안 받으면 옛 빌드가 남긴 대상 브랜치와 비교하거나(작업
                    // 폴더 재사용), 없으면 'unknown revision'으로 빌드가 죽는다(MR-382 #8). 실패하면
                    // 빌드를 죽이지 않고 둘 다 돌린다.
                    def files = []
                    try {
                        withCredentials([gitUsernamePassword(credentialsId: 'gitlab-ketit')]) {
                            sh 'git fetch --no-tags --quiet origin "+refs/heads/${CHANGE_TARGET}:refs/remotes/origin/${CHANGE_TARGET}"'
                        }
                        files = sh(returnStdout: true,
                                   script: 'git diff --name-only "origin/${CHANGE_TARGET}...HEAD"')
                                .trim().split('\n').findAll { it }
                    } catch (err) {
                        echo "변경 파일을 구하지 못해 프론트·백엔드를 모두 돌린다: ${err.message}"
                    }
                    def code = files.findAll { !(it.startsWith('docs/') || it.endsWith('.md')) }
                    def other = code.findAll { !(it.startsWith('frontend/') || it.startsWith('backend/')) }
                    boolean all = files.isEmpty() || !other.isEmpty()
                    env.RUN_FRONTEND = (all || code.any { it.startsWith('frontend/') }).toString()
                    env.RUN_BACKEND = (all || code.any { it.startsWith('backend/') }).toString()
                    env.DOCS_ONLY = (env.RUN_FRONTEND == 'false' && env.RUN_BACKEND == 'false').toString()
                    // 프론트는 바뀐 파일과 관련된 테스트만 돌린다(vitest related, 빌드는 늘 전체). CI 이미지·CPU 2개
                    // 실측: 전체 323초, 관련 18파일 96초, 76파일 219초. 설정·테스트 공통 설정이 바뀌었거나
                    // 파일이 지워졌으면 전체를 돈다 — 지운 파일을 쓰던 테스트는 관련 목록에 안 잡힌다.
                    def fe = code.findAll { it.startsWith('frontend/') }
                    def deleted = []
                    if (!all && !fe.isEmpty()) {
                        try {
                            deleted = sh(returnStdout: true,
                                         script: 'git diff --name-only --diff-filter=D "origin/${CHANGE_TARGET}...HEAD"')
                                    .trim().split('\n').findAll { it }
                        } catch (err) { deleted = ['?'] }
                    }
                    boolean related = !all && !fe.isEmpty() && deleted.isEmpty() &&
                            fe.every { it.startsWith('frontend/src/') && !it.startsWith('frontend/src/test/') }
                    env.FRONTEND_RELATED = related ? fe.collect { it.substring('frontend/'.length()) }.join(' ') : ''
                    echo "MR 변경 파일 ${files.size()}개 → 프론트: ${env.RUN_FRONTEND}(${related ? '관련 테스트만' : '전체'}), 백엔드: ${env.RUN_BACKEND}, 문서 전용: ${env.DOCS_ONLY}"
                }
            }
        }

        // 프론트 빌드와 백엔드 테스트는 서로의 산출물을 쓰지 않는다. 각자 다른 컨테이너에서
        // 다른 디렉터리를 읽으므로 같이 돌려도 섞일 것이 없다. 둘 중 하나라도 실패하면
        // 뒤 단계로 가지 않는 것은 순차일 때와 같다.
        stage('빌드·테스트') {
            when { expression { env.DOCS_ONLY != 'true' } }
            parallel {
                stage('프론트엔드 테스트·빌드') {
                    when { expression { env.RUN_FRONTEND != 'false' } }
                    steps {
                        // 서버에 node를 설치하지 않는다. 목업 스위치를 끄고 API_BASE_URL을 비워
                        // 같은 오리진으로 호출하게 만든다(nginx가 /api를 프록시한다).
                        //
                        // **테스트를 빌드보다 먼저 돌린다.** 빌드(`tsc -b && vite build`)는 타입만
                        // 보므로, 타입은 맞는데 동작이 깨진 변경이 그대로 통과해 배포까지 갔다.
                        // 테스트가 없던 동안 실패가 세 번 조용히 쌓였다 — 1개(S15P21B105-204),
                        // 42개(-220), 4개(-200). 아무도 그것을 보지 못한 이유가 이 자리에 있었다.
                        //
                        // 위의 `VITE_USE_MOCK_API=false`는 테스트에 영향을 주지 않는다.
                        // `src/config/runtime.ts`가 `MODE === 'test'`면 환경변수와 무관하게
                        // 목업을 쓴다 — 테스트가 실제 백엔드를 부르는 일은 없다.
                        sh '''
                            TESTS="npm run test"
                            if [ "${SKIP_FRONTEND_TESTS:-false}" = true ]; then TESTS="true"; fi
                            if [ -n "${FRONTEND_RELATED:-}" ]; then TESTS="npx vitest related --run ${FRONTEND_RELATED}"; fi
                            docker run --rm \
                              --user 1000:1000 \
                              -e npm_config_cache=/tmp/.npm \
                              -e VITE_API_BASE_URL= \
                              -e VITE_USE_MOCK_API=false \
                              -e VITE_TOSS_CLIENT_KEY="${TOSS_CLIENT_KEY}" \
                              -e VITE_SUPPORT_EMAIL="${SUPPORT_EMAIL}" \
                              -v "${WORKSPACE_ON_HOST}/frontend":/app \
                              -w /app \
                              node:22-alpine \
                              sh -c "npm ci && ${TESTS} && npm run build"
                        '''
                    }
                }

                stage('백엔드 테스트') {
                    when { expression { env.RUN_BACKEND != 'false' } }
                    steps {
                        // Testcontainers가 테스트마다 MySQL을 띄운다. Jenkins가 컨테이너 안에 있어서
                        // 두 가지가 필요했다.
                        //
                        //   1) --network host — 없으면 Ryuk이 172.17.0.1:32768에 못 붙는다. 컨테이너가
                        //      호스트의 게시 포트로 되돌아오는 경로를 ufw가 막기 때문이다. 방화벽을
                        //      열어 주는 대신 네트워크를 호스트와 공유해 localhost로 닿게 한다.
                        //   2) docker socket — 테스트가 스스로 MySQL 컨테이너를 띄운다.
                        //
                        // Gradle 배포본과 의존성은 이름 있는 볼륨에 캐시한다. 첫 실행만 느리다.
                        //
                        // 재시도를 두지 않는다. 실패는 실패로 남겨 배포를 막는다 — 플래키 테스트를
                        // 재시도로 덮으면 진짜 회귀도 같이 덮인다. 유일하게 흔들렸던
                        // OfferConcurrencyTest는 S15P21B105-105에서 기대값을 고쳤다.
                        sh '''
                            # develop에서 백엔드가 안 바뀌었으면 테스트 없이 배포할 jar만 만든다.
                            GRADLE_TASKS="cleanTest test bootJar"
                            if [ "${SKIP_BACKEND_TESTS:-false}" = true ]; then GRADLE_TASKS="bootJar"; fi
                            docker run --rm \
                              --network host \
                              -v /var/run/docker.sock:/var/run/docker.sock \
                              -v "${WORKSPACE_ON_HOST}/backend":/src \
                              -v getit-gradle-cache:/gradle-home \
                              -w /src \
                              -e GRADLE_USER_HOME=/gradle-home \
                              eclipse-temurin:21-jdk \
                              ./gradlew --no-daemon ${GRADLE_TASKS}
                        '''
                    }
                    post {
                        always {
                            junit allowEmptyResults: true,
                                  testResults: 'backend/build/test-results/test/*.xml'
                            // 위 컨테이너가 root로 돌아 backend/build·.gradle이 root 소유가 된다. 그러면
                            // 브랜치·MR이 없어진 뒤 Jenkins(uid 1000)가 작업 폴더를 못 지워 쌓인다
                            // (2026-09-25 기준 3.3GB, S15P21B105-302). 컨테이너를 1000으로 돌리려면
                            // docker socket·Gradle 캐시 볼륨 권한까지 바꿔야 해서, 끝나고 소유자만 돌려준다.
                            sh '''
                                docker run --rm -v "${WORKSPACE_ON_HOST}/backend":/src --entrypoint sh \
                                  eclipse-temurin:21-jdk -c 'chown -R 1000:1000 /src/build /src/.gradle 2>/dev/null; true'
                            '''
                        }
                    }
                }
            }
        }

        // 승인이 파일 동기화보다 먼저다. 동기화가 새 프론트 빌드를 운영 web 디렉터리에 바로 복사하고
        // nginx가 그 디렉터리를 그대로 서비스하므로, 순서가 반대면 승인 전에 운영 화면이 바뀌고
        // 거절·타임아웃이어도 되돌아가지 않는다(화면만 새 버전, 백엔드는 옛 버전). develop은 승인이
        // 없어 드러나지 않았다(S15P21B105-302).
        stage('운영 배포 승인') {
            when { expression { env.TARGET_ENV == 'prod' } }
            steps {
                // 운영은 사람이 눌러야 나간다. 개발 환경에서 같은 절차가 이미 돌았으므로
                // 이 단계는 새 배포가 아니라 검증된 것의 승격이다.
                timeout(time: 20, unit: 'MINUTES') {
                    input message: "운영(${env.PUBLIC_URL})에 배포한다. 개발 환경에서 확인했나?", ok: '배포'
                }
            }
        }

        stage('배포 파일 동기화') {
            when { expression { env.TARGET_ENV != 'none' } }
            steps {
                // rsync가 Jenkins 이미지에 없어서 tar로 옮긴다. build·.gradle은 이미지
                // 빌드가 컨테이너 안에서 다시 만들므로 보내지 않는다.
                sh '''
                    set -e
                    rm -rf "${STACK_DIR}/backend"
                    mkdir -p "${STACK_DIR}/backend"
                    # build 전체는 보내지 않지만 bootJar 산출물만은 보낸다. 이미지가 그 jar를
                    # 그대로 담기 때문이다(backend/Dockerfile). 위에서 backend를 통째로 지우고
                    # 시작하므로 옛 jar가 남아 섞일 일은 없다.
                    tar -c --exclude=./build --exclude=./.gradle --exclude=./data \
                        --exclude=./.env -C backend . | tar -x -C "${STACK_DIR}/backend"
                    mkdir -p "${STACK_DIR}/backend/build/libs"
                    cp backend/build/libs/*.jar "${STACK_DIR}/backend/build/libs/"

                    # deploy/${ENV_FILE}은 서버에만 있는 실제 키다. 절대 덮어쓰지 않는다.
                    mkdir -p "${STACK_DIR}/deploy"
                    cp deploy/docker-compose.yml deploy/nginx.conf \
                       deploy/.env.example deploy/.env.dev.example \
                       "${STACK_DIR}/deploy/"
                    mkdir -p "${STACK_DIR}/deploy/backup"
                    cp deploy/backup/backup.sh "${STACK_DIR}/deploy/backup/"

                    # index.html 같은 루트 파일은 교체하되 assets는 보존한다. 배포 전에 화면을
                    # 열어 둔 브라우저는 이전 해시 청크를 나중에 요청할 수 있다. assets까지 먼저
                    # 지우면 그 요청이 404가 되어 화면 이동이 간헐적으로 깨진다. 해시 파일은 새
                    # 파일과 이름이 겹치지 않으므로 이전 배포분을 남긴 채 새 빌드를 덮어쓴다.
                    # 디렉터리 자체를 유지하는 것은 nginx 바인드 마운트의 inode도 보존한다.
                    #
                    # 지우는 일은 -delete가 아니라 rm -rf가 한다. -delete는 비어 있지 않은
                    # 디렉터리에서 실패하는데, 루트에는 payment/가 있다. 실패하면 set -e가
                    # 바로 아래 cp 전에 스크립트를 끊어, 루트 파일만 사라지고 새 빌드는
                    # 복사되지 않은 상태로 남는다. index.html이 없으면 nginx는 /에 403을,
                    # try_files로 index.html을 찾는 나머지 경로에 500을 낸다(빌드 149).
                    mkdir -p "${STACK_DIR}/deploy/web"
                    find "${STACK_DIR}/deploy/web" -mindepth 1 -maxdepth 1 ! -name assets -exec rm -rf {} +
                    cp -r frontend/dist/. "${STACK_DIR}/deploy/web/"
                '''
            }
        }

        // 새 백엔드는 뜨면서 DB 구조를 바꾼다(Flyway). 되돌릴 지점을 그 직전에 남기고, 남기지 못하면
        // 배포하지 않는다. 되돌리는 순서는 deploy/backup/README.md에 있다.
        stage('배포 전 백업') {
            when { expression { env.TARGET_ENV != 'none' } }
            steps {
                // --no-deps가 없으면 compose가 백업보다 먼저 새 설정으로 MySQL을 다시 만들 수 있다.
                sh '''
                    set -e
                    if ! docker volume inspect "${COMPOSE_PROJECT}_mysql-data" > /dev/null 2>&1; then
                        echo "DB 볼륨이 아직 없다. 첫 배포라 백업할 것이 없다."
                        exit 0
                    fi
                    cd "${STACK_DIR}/deploy"
                    docker compose --env-file "${ENV_FILE}" -p "${COMPOSE_PROJECT}" run --rm --no-deps -T backup now deploy
                '''
            }
        }

        stage('컨테이너 기동') {
            when { expression { env.TARGET_ENV != 'none' } }
            steps {
                // env 파일이 없으면 여기서 멈추는 편이 낫다. 없는 채로 올리면 DB 비밀번호가
                // 빈 값이 되어 MySQL이 새 자격증명으로 뜨고, 그때부터 백엔드가 붙지 못한다.
                sh '''
                    set -e
                    test -f "${STACK_DIR}/deploy/${ENV_FILE}" \
                      || { echo "deploy/${ENV_FILE}이 없다. 서버에서 먼저 만든다."; exit 1; }
                    cd "${STACK_DIR}/deploy"
                    docker compose --env-file "${ENV_FILE}" -p "${COMPOSE_PROJECT}" up -d --build
                '''
            }
        }

        stage('점검') {
            when { expression { env.TARGET_ENV != 'none' } }
            steps {
                // 컨테이너가 떴다는 것과 애플리케이션이 뜬 것은 다르다. Flyway 검증이나
                // 엔티티 매핑이 어긋나면 기동 중에 죽는데, compose는 성공으로 끝난다.
                sh '''
                    set -e
                    # Jenkins 컨테이너는 배포 compose 네트워크에 없다. 컨테이너 이름으로는
                    # 못 닿으므로 공개 주소로 확인한다 — 사용자가 실제로 쓰는 경로와 같다.
                    # 2초 간격 100회. 총 대기 한도는 5초 간격 40회였을 때와 같은 200초다.
                    # 간격만 좁혔다 — 애플리케이션이 뜬 시점과 그것을 알아채는 시점의 차이다.
                    for i in $(seq 1 100); do
                        body=$(curl -fsS -m 5 "${PUBLIC_URL}/actuator/health" 2>/dev/null || true)
                        case "$body" in
                            *'"status":"UP"'*) echo "health OK: $body"; exit 0 ;;
                        esac
                        sleep 2
                    done
                    echo "health 응답이 200 UP이 되지 않았다."
                    docker logs --tail 60 "${STACK_NAME}-backend"
                    exit 1
                '''
            }
        }
    }

    post {
        success {
            script {
                if (env.TARGET_ENV == 'none') {
                    echo "배포하지 않았다. 브랜치 '${branchName()}'는 배포 대상이 아니다(develop·master만 배포한다)."
                    // 배포가 없었으면 알리지 않는다. feature 브랜치 테스트까지 알리면
                    // 채널이 하루에 수십 줄이 되고 아무도 읽지 않게 된다.
                } else {
                    echo "${env.TARGET_ENV} 환경 배포 완료: ${env.PUBLIC_URL}"
                    notifyMattermost(":white_check_mark: **${env.TARGET_ENV} 배포 완료** — ${branchName()} #${env.BUILD_NUMBER} | ${env.PUBLIC_URL} | [빌드 로그](${env.BUILD_URL})")
                }
            }
        }
        failure {
            // -p가 없으면 두 환경 모두 부모 디렉터리 이름(deploy)이 프로젝트가 되어
            // 개발 배포가 실패했는데 운영 컨테이너 목록이 찍힌다.
            sh 'docker compose -f "${STACK_DIR}/deploy/docker-compose.yml" -p "${COMPOSE_PROJECT}" ps || true'
            // 실패는 브랜치와 무관하게 알린다. 테스트만 돌린 feature 브랜치라도 develop에
            // 올라가기 전에 알아야 할 정보다.
            notifyMattermost(":x: **빌드 실패 (${env.TARGET_ENV})** — ${branchName()} #${env.BUILD_NUMBER} | 실패 단계는 로그에서 확인한다 | [빌드 로그](${env.BUILD_URL})")
        }
        aborted {
            // 운영 승인 단계에서 20분 타임아웃으로 끊긴 경우가 대부분이다. 승인 대기를
            // 놓쳤다는 뜻이므로 알려야 한다.
            notifyMattermost(":warning: **빌드 중단 (${env.TARGET_ENV})** — ${branchName()} #${env.BUILD_NUMBER} | 승인 대기 시간이 지났을 수 있다 | [빌드 로그](${env.BUILD_URL})")
        }
    }
}
