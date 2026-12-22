# 이미 떠 있는 컨테이너를 빌려 쓸 때의 설정 예시. work/(추적하지 않음)에 복사해 채운 뒤 source 한다.
#   mkdir -p tools/load-test/work && cp tools/load-test/env.example.sh tools/load-test/work/borrowed.sh
#   . tools/load-test/work/borrowed.sh && tools/load-test/run.sh up
# 비밀값을 채운 파일은 커밋하지 않는다.
export LOADTEST_ENV=borrowed
export LOADTEST_MYSQL='<MySQL 컨테이너 이름>'
export LOADTEST_RABBIT='<RabbitMQ 컨테이너 이름>'
export LOADTEST_DB_PORT='<127.0.0.1에 열린 MySQL 포트>'
export LOADTEST_DB_PASSWORD='<MySQL root 비밀번호>'
export LOADTEST_RABBIT_PORT='<127.0.0.1에 열린 AMQP 포트>'
export LOADTEST_RABBIT_USER='<RabbitMQ 계정>'
export LOADTEST_RABBIT_PASSWORD='<RabbitMQ 비밀번호>'
# export LOADTEST_DB=getit_loadtest   # 측정 전용 DB 이름. 다른 용도의 DB를 적지 않는다
