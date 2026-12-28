<div align="center">

# 📟 monitoring — 실적 상시 모니터링

**지정한 쿼리를 주기적으로 실행해 최신 실적을 보여 주는 모니터링 도구**

![Java](https://img.shields.io/badge/Java%2017+-ED8B00?style=flat-square&logo=openjdk&logoColor=white)
![Swing](https://img.shields.io/badge/UI-Swing-5382A1?style=flat-square)
![JDBC](https://img.shields.io/badge/DB-JDBC%20(Tibero%20%C2%B7%20Oracle%20%C2%B7%20%E2%80%A6)-4479A1?style=flat-square)

</div>

## 만든 이유

특정 실적을 확인할 때마다 DBMS에서 직접 조회하고 결과를 기다려야 했습니다.
필요한 조회를 미리 지정해 두고 결과를 상시 갱신하면 언제든 바로 확인하고 피드백할 수 있어 만들었습니다.

## 기능

- **SQL별 탭**: 등록한 SQL마다 탭이 생기고, 각각 설정한 주기(분)로 자동 실행됩니다. 다음 실행까지 남은 시간도 표시합니다.
- **SQL 관리**: 관리 탭에서 SQL을 등록·수정·삭제하고 실행주기를 정합니다. 저장하면 바로 다시 조회합니다.
- **조회일자**: 기본값은 오늘이며, 과거 날짜(YYYYMMDD)도 입력할 수 있습니다. 쿼리의 날짜 조건은 자동으로 바뀝니다.
- **수동 실행**: 주기와 관계없이 바로 조회합니다.
- **결과 유지**: 조회에 실패하면 이전 결과를 유지하고 오류 내용을 표시합니다.
- **필터·복사**: 결과 표는 검색어와 컬럼 제목의 `▼` 값 선택으로 거를 수 있고, Ctrl+C로 행 전체 또는 선택한 셀만 복사합니다.
- **DB 선택**: `db.properties`에 `dev.*` 접속을 넣으면 화면 상단에서 DB를 바꿀 수 있습니다.
- **주문생성하기**: 시험용 입고/출고 주문을 인터페이스 테이블에 넣고 연계 서버로 전송합니다. 테이블/SQL, 코드, 서버 주소는 `orders.properties`에서 읽습니다. `orders.properties.example`을 복사해 실제 값을 넣으세요(커밋되지 않음).

## 실행

1. JDK 17 이상을 준비합니다.
2. 쓰는 DB의 JDBC 드라이버 jar를 `lib/`에 넣습니다. (Tibero, Oracle 등. 드라이버는 라이선스 때문에 저장소에 포함하지 않습니다)
3. `db.properties.example`을 `db.properties`로 복사하고 접속 정보를 입력합니다. 이 파일은 커밋되지 않습니다.
4. `run.bat`을 실행합니다. 최초 실행 때는 `모니터링쿼리.SQL`이 첫 SQL로 등록되고 `queries.properties`가 자동 생성됩니다.
5. **SQL 관리 탭**에서 보고 싶은 실적 쿼리를 등록하고 실행주기(분)를 정합니다. 조회일자를 적용할 SQL에는 `TO_CHAR(REG_DT, 'YYYYMMDD') = '......'` 조건을 넣습니다.

`queries.properties`에는 실제 쿼리가 들어가므로 커밋되지 않습니다. 형식은 `queries.properties.example`을 참고하세요.

```properties
url=jdbc:tibero:thin:@HOST:PORT:SID
username=USER
password=CHANGE_ME
driver=com.tmax.tibero.jdbc.TbDriver   # Oracle이면 oracle.jdbc.OracleDriver
sql.file=모니터링쿼리.SQL    # 최초 실행 때 첫 SQL로 등록할 파일
interval.seconds=300        # 첫 SQL의 실행주기 초기값(분 = 초/60). 이후에는 화면에서 관리
title=인터페이스 실적 모니터링
```

창 없이 접속과 쿼리만 점검하려면:

```bat
javac -encoding UTF-8 -d out Monitor.java
java -cp "out;lib\*" Monitor --once
```

> 저장소의 `모니터링쿼리.SQL`은 구조만 보여 주는 예시이며, 테이블명과 코드는 실제와 다릅니다.
