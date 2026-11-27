package com.omarea.ui

import android.app.Activity
import android.graphics.drawable.Drawable
import android.util.TypedValue
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.FragmentPagerAdapter
import androidx.viewpager.widget.ViewPager
import com.google.android.material.tabs.TabLayout
import com.omarea.vtools.R

class TabIconHelper2(
        private var tabLayout: TabLayout,
        private var viewPager: ViewPager,
        private var activity: Activity,
        private val supportFragmentManager: FragmentManager,
        private var layout: Int = R.layout.list_item_tab,
        private val fadeDistantTabs: Boolean = false
) {
    private val fragments = ArrayList<Fragment>()
    private var views = ArrayList<View>()
    private var tabsInited = false
    public val adapter = object : FragmentPagerAdapter(supportFragmentManager) {
        override fun getCount(): Int {
            return fragments.size
        }

        override fun getItem(position: Int): Fragment {
            return fragments.get(position)
        }

        override fun getPageTitle(position: Int): CharSequence {
            return "" // titles.get(position)
        }
    }

    fun newTabSpec(drawable: Drawable, fragment: Fragment): String {
        return newTabSpec("", drawable, fragment)
    }

    fun newTabSpec(text: String, drawable: Drawable, fragment: Fragment): String {
        val layout = View.inflate(activity, layout, null)
        val imageView = layout.findViewById<ImageView>(R.id.ItemIcon)
        val textView = layout.findViewById<TextView>(R.id.ItemTitle)
        val tabId = "tab_" + views.size

        textView.setText(text)

        // val tintIcon = DrawableCompat.wrap(view.drawable)
        // val csl = getResources().getColorStateList(R.color.colorAccent)
        // DrawableCompat.setTintList(tintIcon, csl)
        // imageView.setImageDrawable(tintIcon)
        // imageView.setColorFilter(getColorAccent())

        if (views.size != 0) {
            layout.alpha = 0.3f
        }
        imageView.setImageDrawable(drawable)
        views.add(layout)

        fragments.add(fragment)
        adapter.notifyDataSetChanged()

        if (fadeDistantTabs) {
            tabLayout.addTab(tabLayout.newTab().setCustomView(layout).setContentDescription(text))
        } else {
            tabsInited = false
        }

        return tabId
    }

    fun getColorAccent(): Int {
        val typedValue = TypedValue()
        this.activity.theme.resolveAttribute(R.attr.colorAccent, typedValue, true)
        return typedValue.data
    }

    fun getTextColorPrimary(): Int {
        val typedValue = TypedValue()
        this.activity.theme.resolveAttribute(android.R.attr.textColorPrimary, typedValue, true)
        return if (typedValue.resourceId != 0) {
            activity.getColor(typedValue.resourceId)
        } else {
            typedValue.data
        }
    }

    fun updateHighlight() {
        val currentTab = tabLayout.selectedTabPosition
        if (currentTab > -1) {
            val accent = getColorAccent()
            val normal = getTextColorPrimary()
            for (i in 0 until tabLayout.tabCount) {
                val tab = tabLayout.getTabAt(i)
                val customView = tab?.customView
                val selected = i == currentTab
                customView?.alpha = if (selected) 1f else 0.45f
                customView?.findViewById<ImageView>(R.id.ItemIcon)?.setColorFilter(if (selected) accent else normal)
                customView?.findViewById<TextView>(R.id.ItemTitle)?.setTextColor(if (selected) accent else normal)
            }
        }
    }

    init {
        if (fadeDistantTabs) {
            viewPager.addOnPageChangeListener(TabLayout.TabLayoutOnPageChangeListener(tabLayout))
        } else {
            tabLayout.setupWithViewPager(viewPager)
        }
        // tabLayout.setSelectedTabIndicatorHeight(0)
        tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            private fun updateTab () {
                if (!fadeDistantTabs && !tabsInited) {
                    for (i in 0 until tabLayout.tabCount) {
                        val tab = tabLayout.getTabAt(i)
                        tab?.setCustomView(views.get(i))
                    }
                    tabsInited = true
                }
                updateHighlight()
            }

            override fun onTabSelected(tab: TabLayout.Tab?) {
                this.updateTab()
                val target = tab?.position ?: return
                if (!fadeDistantTabs || target == viewPager.currentItem) return

                viewPager.animate().cancel()
                viewPager.alpha = 1f
                val distant = kotlin.math.abs(target - viewPager.currentItem) > 1
                if (distant && android.animation.ValueAnimator.areAnimatorsEnabled()) {
                    viewPager.alpha = 0.82f
                    viewPager.setCurrentItem(target, false)
                    viewPager.animate().alpha(1f).setDuration(150).start()
                } else {
                    viewPager.setCurrentItem(target, !distant)
                }
            }

            override fun onTabUnselected(tab: TabLayout.Tab?) {

            }

            override fun onTabReselected(tab: TabLayout.Tab?) {

            }
        })
    }
}
