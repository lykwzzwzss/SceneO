package com.omarea.vtools.fragments

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import com.omarea.permissions.CheckRootStatus
import com.omarea.vtools.R


class FragmentNotRoot : androidx.fragment.app.Fragment() {
    private val btn_retry: android.widget.Button get() = view!!.findViewById(R.id.btn_retry)

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?,
                              savedInstanceState: Bundle?): View? =
            inflater.inflate(R.layout.fragment_not_root, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        btn_retry.setOnClickListener {
            val ctx = context ?: return@setOnClickListener
            CheckRootStatus(ctx, Runnable {
                activity?.let { act ->
                    if (!act.isDestroyed && !act.isFinishing) {
                        act.recreate()
                    }
                }
            }, false, null).forceGetRoot()
        }
    }

    companion object {
        fun createPage(): androidx.fragment.app.Fragment {
            val fragment = FragmentNotRoot()
            return fragment
        }
    }
}
