# 包管理器
## Anaconda

Anaconda 是一个 Python 发行版，内置 conda 包管理器和常用的科学计算包。基本用法如下：

```bash
conda create -n myenv python=3.8   # 创建虚拟环境 myenv，指定 Python 3.8
conda env list                     # 查看已有环境（或 conda info --envs）
conda activate myenv               # 激活（切换到）环境
conda install numpy                # 在当前环境安装包
conda deactivate                   # 退出当前环境
conda remove -n myenv --all        # 删除虚拟环境
```

也可以使用 pip 安装包：

```bash
pip install 包名
```

## UV

UV是一个轻量级的Python包管理器，类似于pip和conda。它可以帮助你创建和管理Python虚拟环境，并安装所需的包。基本用法如下：


### 基本使用
```bash
uv --version                  # 查看版本
uv venv                       # 在当前目录创建 .venv 虚拟环境
uv venv myenv --python 3.12   # 指定环境名和 Python 版本
```

创建后激活环境，按终端选择对应命令：

```powershell
.venv\Scripts\Activate.ps1    # PowerShell
```

```bash
.venv\Scripts\activate.bat    # CMD
```

```bash
source .venv/bin/activate     # Linux / macOS
```

安装和管理包：

```bash
uv pip install numpy                 # 安装包
uv pip install "numpy==1.26.4"       # 安装指定版本
uv pip install -r requirements.txt   # 从 requirements.txt 批量安装
uv pip list                          # 查看已安装的包
uv pip uninstall numpy               # 卸载包
uv pip freeze > requirements.txt     # 导出依赖
```

以项目方式管理依赖（`pyproject.toml` + `uv.lock`）：

```bash
uv init myproject           # 初始化项目
uv add requests             # 添加依赖
uv remove requests          # 移除依赖
uv sync                     # 按 uv.lock 同步环境
uv run python main.py       # 在项目环境中运行
```

管理 Python 版本：

```bash
uv python list              # 查看可用版本
uv python install 3.12      # 安装指定版本
uv python pin 3.12          # 固定项目的 Python 版本
```

## Pip模式和项目模式

UV 有两种使用方式，区别在于虚拟环境和依赖由谁来管理。

Pip 模式沿用 pip 的习惯，`uv pip ...` 默认只往虚拟环境里装，所以要先创建并激活环境，找不到环境时会报错（也可以加 `--system` 直接装进系统环境）：

```bash
uv venv                 # 创建 .venv
uv pip install numpy    # 安装到该环境
```

项目模式则不需要手动创建环境。`pyproject.toml` 声明依赖，`uv.lock` 锁定版本，`.venv` 由 uv 根据这两者自动生成和维护：

```bash
uv init myproject       # 生成 pyproject.toml
uv add requests         # 添加依赖，更新 pyproject.toml 和 uv.lock
uv sync                 # 按 uv.lock 创建/同步 .venv
uv run python main.py   # 在项目环境中运行
```

项目模式下 `.venv` 只是产物：删掉不会丢依赖，`uv sync` 会照 `uv.lock` 重建。所以不用手动执行 `uv venv`，`uv sync` 和 `uv run` 会自动处理环境。

运行脚本同样如此。`uv run` 本质仍是调用 Python，只是替你选好解释器和环境：项目内 `uv run python main.py` 或 `uv run main.py` 都可以；环境已激活时直接用 `python main.py` 也行。单文件脚本还可以在文件头内联声明依赖，交给 `uv run` 临时建环境执行：

```python
# /// script
# dependencies = ["requests"]
# ///
import requests
print(requests.get("https://example.com").status_code)
```

```bash
uv run script.py
```

一句话：Pip 模式要自己建环境，项目模式让 uv 管环境；`uv run` 只是运行入口，不是 Python 的替代品。

