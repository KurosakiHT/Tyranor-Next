package com.tyranor.next.ui.engine

import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.ui.common.AppScreenActivity
import com.tyranor.next.ui.common.motion.ProvideEntrance

/** 某个外置引擎的「已测试游戏」二级页，由引擎页长按弹窗进入。 */
class EngineTestedWorksActivity : AppScreenActivity() {
    /** 缺少有效引擎时不创建页面内容，直接退出。 */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val engine = EngineType.entries.firstOrNull { it.name == intent.getStringExtra(EXTRA_ENGINE) }
        if (engine == null) {
            finish()
            return
        }
        setAppScreenContent {
            ProvideEntrance {
                EngineTestedWorksScreen(engine)
            }
        }
    }

    companion object {
        private const val EXTRA_ENGINE = "extra_engine"

        fun createIntent(context: Context, engine: EngineType): Intent =
            Intent(context, EngineTestedWorksActivity::class.java).putExtra(EXTRA_ENGINE, engine.name)
    }
}
