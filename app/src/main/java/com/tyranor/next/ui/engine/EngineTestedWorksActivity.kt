package com.tyranor.next.ui.engine

import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.tyranor.next.ui.common.AppScreenActivity
import com.tyranor.next.ui.common.motion.ProvideEntrance

/** 某个引擎的「已测试游戏」二级页，由引擎页长按弹窗进入。 */
class EngineTestedWorksActivity : AppScreenActivity() {
    /** 缺少引擎编号时不创建页面内容，直接退出。 */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val engineId = intent.getStringExtra(EXTRA_ENGINE)
        if (engineId.isNullOrEmpty()) {
            finish()
            return
        }
        setAppScreenContent {
            ProvideEntrance {
                EngineTestedWorksScreen(engineId)
            }
        }
    }

    companion object {
        private const val EXTRA_ENGINE = "extra_engine"

        fun createIntent(context: Context, engineId: String): Intent =
            Intent(context, EngineTestedWorksActivity::class.java).putExtra(EXTRA_ENGINE, engineId)
    }
}
