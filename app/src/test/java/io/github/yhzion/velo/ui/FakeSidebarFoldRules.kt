package io.github.yhzion.velo.ui

/**
 * The fold rule for a JVM test, which cannot load the core: the answer the test chose ([answer]), never the rule again
 * (`native/src/sidebar/Folds.zig` and its tests hold it). Without one, every fold stays. [asked] keeps the saved
 * remotes of each question, in order.
 */
internal class FakeSidebarFoldRules(var answer: (List<FoldRemote>, Folds) -> Folds = { _, folds -> folds }) : SidebarFoldRules {
    val asked = mutableListOf<List<FoldRemote>>()

    override fun kept(saved: List<FoldRemote>, folds: Folds): Folds {
        asked += saved
        return answer(saved, folds)
    }
}
