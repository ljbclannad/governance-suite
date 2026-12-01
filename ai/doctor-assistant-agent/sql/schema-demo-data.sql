-- 仅用于人工选择的隔离演示环境；不属于全新初始化入口，默认不执行。
USE doctor_assistant;

-- 插入测试数据
-- =============================================

-- 患者档案
INSERT INTO patient_profile (customer_id, name, age, gender, height, current_weight, target_weight, bmi, chronic_diseases, allergies) VALUES
('C001', '张三', 35, '女', 165.0, 62.0, 55.0, 22.8, '["高血压"]', '[]'),
('C002', '李四', 42, '男', 175.0, 85.0, 75.0, 27.8, '["糖尿病", "高血脂"]', '["青霉素"]'),
('C003', '王五', 28, '女', 160.0, 58.0, 52.0, 22.7, '[]', '[]');

-- 体重记录（最近30天）
INSERT INTO weight_record (customer_id, weight, bmi, record_date) VALUES
('C001', 65.0, 23.9, DATE_SUB(CURDATE(), INTERVAL 30 DAY)),
('C001', 64.5, 23.7, DATE_SUB(CURDATE(), INTERVAL 25 DAY)),
('C001', 63.8, 23.4, DATE_SUB(CURDATE(), INTERVAL 20 DAY)),
('C001', 63.0, 23.1, DATE_SUB(CURDATE(), INTERVAL 15 DAY)),
('C001', 62.5, 22.9, DATE_SUB(CURDATE(), INTERVAL 10 DAY)),
('C001', 62.2, 22.8, DATE_SUB(CURDATE(), INTERVAL 5 DAY)),
('C001', 63.0, 23.1, DATE_SUB(CURDATE(), INTERVAL 2 DAY)),
('C001', 62.0, 22.8, CURDATE());

-- 聊天记录
INSERT INTO chat_message (customer_id, role, content, sentiment) VALUES
('C001', 'USER', '最近感觉有点焦虑，是不是方法不对？', 'NEGATIVE'),
('C001', 'ASSISTANT', '焦虑是正常的，我们一起来看看进展如何。', 'POSITIVE'),
('C001', 'USER', '体重好像又反弹了', 'NEGATIVE'),
('C001', 'ASSISTANT', '短期波动是正常的，重要的是整体趋势。', 'NEUTRAL');

-- 合成处方记录：仅用于验证当前字段映射，不是医疗建议。
INSERT INTO prescription_record (customer_id, doctor_id, medication, dosage, duration, notes)
VALUES ('C001', 'D001', '合成测试药品', '合成测试剂量', '合成测试疗程', '仅用于隔离演示');
