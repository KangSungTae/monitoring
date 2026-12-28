/* 예시 쿼리: 장비(WCS) → WMS 인터페이스 실적 테이블들을 하나로 모아 최신순으로 보여준다.
   테이블·컬럼명은 예시입니다. 실제 환경에 맞게 바꿔 쓰세요.
   TO_CHAR(REG_DT, 'YYYYMMDD') = '......' 조건은 프로그램이 조회일자로 자동 치환하므로 유지해야 합니다. */
SELECT CASE WHEN A.IF_TYPE = 'OUT' AND A.STATUS = '01' THEN '출고 배치할당'
            WHEN A.IF_TYPE = 'OUT' AND A.STATUS = '04' THEN '출고 배치마감'
            WHEN A.IF_TYPE = 'PLT' THEN '팔레트 실적'
            WHEN A.IF_TYPE = 'MOV' THEN '재고 이동'
            WHEN A.IF_TYPE = 'IN'  THEN
                 CASE A.WORK_TYPE WHEN '30' THEN '입고 검수'
                                  WHEN '40' THEN '입고 적치'
                                  WHEN '45' THEN '입고 적치보류'
                 END
            WHEN A.IF_TYPE = 'LINE' THEN
                 CASE WHEN A.STATUS = '01' THEN '라인 작업시작'
                      WHEN A.STATUS = '02' AND A.WORK_TYPE = '20' THEN '라인 수동정지'
                      WHEN A.STATUS = '02' AND A.WORK_TYPE = '30' THEN '라인 고장정지'
                      WHEN A.STATUS = '04' THEN '라인 정상종료'
                 END
       END AS 구분
     , A.REG_DT
     , A.IF_ID
     , A.WORK_ID
     , A.ITEM_CD
     , A.PLT_ID
     , A.QTY
     , A.FROM_LOC
     , A.TO_LOC
  FROM (
       /* 입고 실적 */
       SELECT REG_DT, IF_ID, WORK_ID, IF_TYPE, NULL AS STATUS, WORK_TYPE
            , ITEM_CD, PLT_ID, QTY, NULL AS FROM_LOC, LOC_CD AS TO_LOC
         FROM IF_INBOUND_RESULT
        UNION ALL
       /* 출고 실적 */
       SELECT REG_DT, IF_ID, WORK_ID, IF_TYPE, STATUS, WORK_TYPE
            , ITEM_CD, NULL, NULL, FROM_LOC, TO_LOC
         FROM IF_OUTBOUND_RESULT
        UNION ALL
       /* 재고 이동 */
       SELECT REG_DT, IF_ID, WORK_ID, IF_TYPE, NULL, NULL
            , ITEM_CD, NULL, NULL, FROM_LOC, TO_LOC
         FROM IF_MOVE_RESULT
        UNION ALL
       /* 생산 라인 상태 */
       SELECT REG_DT, IF_ID, WORK_ID, IF_TYPE, STATUS, WORK_TYPE
            , ITEM_CD, NULL, DONE_QTY, NULL, LINE_NO
         FROM IF_LINE_STATUS
       ) A
 WHERE TO_CHAR(REG_DT, 'YYYYMMDD') = '00000000'
 ORDER BY A.REG_DT DESC
