package universe.constellation.orion.viewer.filemanager

import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.FragmentStatePagerAdapter

internal class SimplePagerAdapter(
    fm: FragmentManager,
    private val onFoldersPageAvailable: (FoldersFragment) -> Unit,
) : FragmentStatePagerAdapter(fm) {

    var foldersPage: FoldersFragment? = null
        private set

    override fun instantiateItem(container: ViewGroup, position: Int): Any {
        val page = super.instantiateItem(container, position)
        if (position == 0 && page is FoldersFragment) {
            foldersPage = page
            onFoldersPageAvailable(page)
        }
        return page
    }

    override fun destroyItem(container: ViewGroup, position: Int, item: Any) {
        if (foldersPage === item) foldersPage = null
        super.destroyItem(container, position, item)
    }

    private val fragments: MutableList<Fragment> = arrayListOf(FoldersFragment())

    fun addFragment(fragment: Fragment) {
        fragments.add(fragment)
    }

    override fun getItem(i: Int): Fragment {
        return fragments[i]
    }

    override fun getCount(): Int {
        return fragments.size
    }

}