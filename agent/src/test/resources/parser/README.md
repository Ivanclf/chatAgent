# 测试用二进制样本

`DocParserImplTest.parsesLegacyDocFixture` 需要一份真正的 Word 97 `.doc` 文件：

- 文件名：`legacy-sample.doc`（就放在本目录）
- 内容：任意带中文的 Word 文档
- 生成方式：用 Word / WPS 打开文档 → 另存为 → 选「Word 97-2003 文档 (\*.doc)」

为什么不在仓库里放：`.doc` 是 OLE2 二进制格式，POI 只能读、不能新建，没法像
`.docx` / `.xls` / `.xlsx` / `.pdf` 那样在测试里用 POI / PDFBox 现造；第三方二进制文件
也不适合随仓库分发。

文件不存在时该用例会 **跳过（skip）**，其余用例不受影响。手工验证 `.doc` 抽取是否正常：
把任何真实 `.doc` 放到这个文件名下再跑一遍测试即可。
