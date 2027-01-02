// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.core.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.*;

import java.util.List;

/**
 * What the script editor completes from: the flat list the editor has always read ({@link #items}, kept for
 * extensions that reference it), the same as structured modules for a completion that knows what comes after
 * a module's dot, and the syntax snippets on their own.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "脚本编辑器的补全目录")
public class ScriptCompletionCatalog {

    @Schema(description = "扁平提示列表：语法片段与模块方法模板（meta/caption/value/score）")
    private List<ScriptEditorCompletion> items;

    @Schema(description = "模块及其方法")
    private List<ScriptModuleDoc> modules;

    @Schema(description = "语法片段")
    private List<ScriptEditorCompletion> snippets;

    @Schema(description = "链式对象及其方法（db.table 的 DbWhere / DbTable）：不是绑定变量，方法在链上任意位置可调，供悬停与成员补全用")
    private List<ScriptModuleDoc> chains;

    @Schema(description = "共享脚本函数：fn. 后提议；空列表 = 没有可调用的函数（或服务未接注册表）")
    private List<ScriptFunctionDoc> functions;
}
