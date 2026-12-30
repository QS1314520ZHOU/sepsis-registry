# 在线 K-means 真实数据验证

验证时间：2026-11-27T21:20:04+08:00
数据：本机 MongoDB `sepsis_registry` / `SmartCare`；队列 2843 人，成人 2830 人。
模型版本：`kmeans-four-window-v1`；模型 SHA-256：`1f9b54b23061204866a7944c0848508fbbd143a873cd3ffda5c9b9d84286ee4c`；选中 seed：13。
当前 K=2 纳入 1223 人，分组 443 / 780；惯性 16215.3597。
用保存的预处理参数和簇中心回投既有队列，与已存标签一致率：100.0%。
观测特征数：最少 10/16，均值 14.983/16。
10 次不同随机初始化的两两 ARI 均值/最小值：0.9993 / 0.9967；相对在线标签 ARI 均值/最小值：0.997 / 0.9967。
20 次 80% 子抽样后回投完整队列的 ARI 均值/最小值：0.9493 / 0.8366。
按项目要求（死亡 + 非医嘱离院计死亡）：各组已知结局 [436, 764] 人，死亡 [89, 91] 人，死亡率 [20.41, 11.91]%；未调整 OR(组2 vs 组1)=0.5272，95%CI=[0.383, 0.7257]，Pearson p=7.279579438300534e-05。
仅按源字段‘死亡’定义：死亡 [76, 73] 人，死亡率 [17.43, 9.55]%；调整年龄、性别、ICD入组来源后 OR(组2 vs 组1)=0.5157，95%CI=[0.3624, 0.7337]，Wald p=0.0002324350512953739（完整病例 n=1200）。

K=2–6 的惯性与组大小见下方 JSON：

```json
[
  {
    "k": 2,
    "inertia": 16215.3597,
    "clusterSizes": [
      {
        "cluster": 1,
        "patients": 443
      },
      {
        "cluster": 2,
        "patients": 780
      }
    ]
  },
  {
    "k": 3,
    "inertia": 14599.5014,
    "clusterSizes": [
      {
        "cluster": 1,
        "patients": 442
      },
      {
        "cluster": 2,
        "patients": 338
      },
      {
        "cluster": 3,
        "patients": 443
      }
    ]
  },
  {
    "k": 4,
    "inertia": 13724.4913,
    "clusterSizes": [
      {
        "cluster": 1,
        "patients": 413
      },
      {
        "cluster": 2,
        "patients": 173
      },
      {
        "cluster": 3,
        "patients": 220
      },
      {
        "cluster": 4,
        "patients": 417
      }
    ]
  },
  {
    "k": 5,
    "inertia": 12985.9308,
    "clusterSizes": [
      {
        "cluster": 1,
        "patients": 355
      },
      {
        "cluster": 2,
        "patients": 138
      },
      {
        "cluster": 3,
        "patients": 255
      },
      {
        "cluster": 4,
        "patients": 284
      },
      {
        "cluster": 5,
        "patients": 191
      }
    ]
  },
  {
    "k": 6,
    "inertia": 12405.9825,
    "clusterSizes": [
      {
        "cluster": 1,
        "patients": 116
      },
      {
        "cluster": 2,
        "patients": 316
      },
      {
        "cluster": 3,
        "patients": 250
      },
      {
        "cluster": 4,
        "patients": 229
      },
      {
        "cluster": 5,
        "patients": 129
      },
      {
        "cluster": 6,
        "patients": 183
      }
    ]
  }
]
```

解释限制：ARI 是算法分群稳定性指标；死亡关联是未调整的观察性分析，不代表治疗效应，也不能作为临床分型用药依据。
