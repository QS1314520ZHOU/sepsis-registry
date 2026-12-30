# ETL 明细抽取测试用例

**编号：** ETL-DETAIL-001  
**目的：** 验证队列患者能按 `hisPid` 关联到 DataCenter 检验，并按 `patientId` 关联到 SmartCare 用药，最终在患者详情页展示。

## 前置条件

- MongoDB 中 SmartCare、DataCenter、icu_sepsis_dgx 三库认证成功。
- 副本集公布的所有成员地址和端口都可从应用服务器访问。
- 使用一名在 DataCenter 检验表或 SmartCare 执行用药表中确有记录的队列患者。

## 操作步骤与预期结果

1. 打开“队列总览”，点击“重建队列并提取明细”。请求应成功返回队列人数、明细处理人数、命中检验人数和命中抗菌药人数。
2. 确认 `details.labPatients > 0`、`details.abxPatients > 0`；数据质量页的检验和抗菌药记录数均大于 0。
3. 打开一名已命中明细的患者，检验时序和抗菌药标签页应有记录，数据来源页应显示源集合及来源记录标识。
4. 检查另一名没有源记录的患者，页面应明确显示该患者暂无明细，不得把其他患者记录关联过来。

## 自动化检查

`backend/src/test/java/org/icu/registry/etl/EtlServiceTest.java` 模拟一条检验和一条抗菌药源记录，验证 ETL 返回命中人数并将两条记录写入队列库。

## 真实备份字段核对

对 `D:\2026_11_24_10_01_57.7z` 中 `DataCenter/VI_ICU_EXAM_ITEM.bson` 的结构核对显示：共 152,280 条记录，`hisPid`、`itemCode`、`itemName`、`result`、`unit` 为字符串，`authTime` 为日期；其中 8,827 条符合当前 ETL 关键检验名称/编码筛选。未输出患者身份字段。

## 连接方式

按当前部署要求使用单节点直连 `192.168.10.183:32121`，不做副本集发现。启动后应只连接该地址，不应再尝试访问副本集公布的 `:32123`。
