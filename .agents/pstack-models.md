# pstack model configuration. One line per role. Delete a line to fall back to the skill default.
# `inherit-parent` or `auto` as a value: the role runs on the parent chat model (omit the subagent `model` and spawn a general-purpose subagent). Alias entries in a panel list still count toward its fan-out.
# Antigravity: a value is an `invoke_subagent` Model tier (`inherit`, `flash_lite`, `flash`, `pro`). Pass it as `Model` on every spawn. Tiers carry no effort setting, so the budget line records intent only. Tiers do not pin vendors, so panel entries are independent runs, not guaranteed cross-vendor (see docs/harness/antigravity.md).
# defaults: 3
# budget: medium (high)
feature, refactoring: pro
bug-fix: pro
perf-issue: pro
hillclimb: pro
judgment and prose: pro
arena runners: pro, pro, inherit-parent
arena cross-judge pool: pro, inherit-parent
swarm workers: pro
interrogate reviewers: pro, pro, inherit-parent
