package com.kieronquinn.app.ambientmusicmod.ui.screens.lockscreen.position

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.AnimatedVectorDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.navigation.fragment.navArgs
import com.kieronquinn.app.ambientmusicmod.R
import com.kieronquinn.app.ambientmusicmod.databinding.FragmentLockscreenPositionBinding
import com.kieronquinn.app.ambientmusicmod.databinding.OverlayNowPlayingBinding
import com.kieronquinn.app.ambientmusicmod.databinding.OverlayNowPlayingClassicBinding
import com.kieronquinn.app.ambientmusicmod.model.lockscreenoverlay.LockscreenOverlayStyle
import com.kieronquinn.app.ambientmusicmod.ui.base.BoundFragment
import com.kieronquinn.app.ambientmusicmod.utils.extensions.measureSize
import com.kieronquinn.app.ambientmusicmod.utils.extensions.screenHeightPx
import com.kieronquinn.app.ambientmusicmod.utils.extensions.whenResumed
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import org.koin.androidx.viewmodel.ext.android.viewModel
import java.io.File
import kotlin.math.roundToInt

class LockScreenPositionFragment: BoundFragment<FragmentLockscreenPositionBinding>(FragmentLockscreenPositionBinding::inflate) {

    private val viewModel by viewModel<LockScreenPositionViewModel>()
    private val args by navArgs<LockScreenPositionFragmentArgs>()
    private var overlayView: View? = null
    private var dragOffset = 0f

    private val yPos by lazy {
        MutableStateFlow(viewModel.initialYPos)
    }

    private val windowManager by lazy {
        requireContext().getSystemService(Context.WINDOW_SERVICE) as WindowManager
    }

    private val screenHeight
        get() = windowManager.screenHeightPx()

    private val backdropFile by lazy {
        File(requireContext().filesDir, "position_backdrop.img")
    }

    private val pickBackdrop = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri ?: return@registerForActivityResult
        runCatching {
            requireContext().contentResolver.openInputStream(uri)?.use { input ->
                backdropFile.outputStream().use { input.copyTo(it) }
            }
        }
        showBackdrop()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.root.addOverlay()
        setupReset()
        setupBack()
        setupSave()
        setupPanel()
        showBackdrop()
        Toast.makeText(requireContext(), R.string.lockscreen_position_toast, Toast.LENGTH_LONG)
            .show()
    }

    private fun setupReset() {
        binding.root.setOnLongClickListener {
            applyYPos(0)
            true
        }
    }

    private fun setupBack() {
        requireActivity().onBackPressedDispatcher.addCallback(
            viewLifecycleOwner,
            object: OnBackPressedCallback(true)
            {
                override fun handleOnBackPressed() {
                    viewModel.onBackPressed()
                }
            }
        )
    }

    private fun setupSave() = whenResumed {
        yPos.debounce(250L).collectLatest {
            viewModel.commit(it)
        }
    }

    private fun setupPanel() = with(binding) {
        positionUp10.setOnClickListener { applyYPos(yPos.value - 10) }
        positionUp1.setOnClickListener { applyYPos(yPos.value - 1) }
        positionDown1.setOnClickListener { applyYPos(yPos.value + 1) }
        positionDown10.setOnClickListener { applyYPos(yPos.value + 10) }
        positionReset.setOnClickListener { applyYPos(0) }
        positionChoose.setOnClickListener { pickBackdrop.launch("image/*") }
        positionPanel.bringToFront()
    }

    private fun showBackdrop() {
        if(!backdropFile.exists()) return
        binding.positionBackdrop.setImageURI(Uri.fromFile(backdropFile))
        binding.positionBackdrop.isVisible = true
    }

    override fun onDestroyView() {
        super.onDestroyView()
        overlayView = null
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun FrameLayout.addOverlay() {
        val overlayBinding = when(args.overlayStyle){
            LockscreenOverlayStyle.NEW -> {
                OverlayNowPlayingBinding.inflate(layoutInflater).apply {
                    nowPlayingText.text = getString(R.string.item_nowplaying_header_preview)
                    nowPlayingText.setTextColor(Color.WHITE)
                    nowPlayingIcon.imageTintList = ColorStateList.valueOf(Color.WHITE)
                    (nowPlayingIcon.drawable as AnimatedVectorDrawable).start()
                }
            }
            LockscreenOverlayStyle.CLASSIC -> {
                OverlayNowPlayingClassicBinding.inflate(layoutInflater).apply {
                    nowPlayingText.text = getString(R.string.item_nowplaying_header_preview)
                    nowPlayingText.setTextColor(Color.WHITE)
                    nowPlayingIcon.imageTintList = ColorStateList.valueOf(Color.WHITE)
                    (nowPlayingIcon.drawable as AnimatedVectorDrawable).start()
                }
            }
        }
        val root = overlayBinding.root
        overlayView = root
        val layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        }
        root.setOnTouchListener { view, motionEvent ->
            onTouch(view, motionEvent)
            true
        }
        addView(root, layoutParams)
        binding.positionPanel.bringToFront()
        post { applyYPos(yPos.value) }
    }

    private fun overlayHeight(overlay: View): Int {
        return overlay.height.takeIf { it > 0 } ?: overlay.measureSize(windowManager).second
    }

    private fun rootTop(): Int {
        val location = IntArray(2)
        binding.root.getLocationOnScreen(location)
        return location[1]
    }

    /**
     *  The position is the offset of the overlay's centre from the centre of the screen. This
     *  is the same maths the accessibility service uses, so the preview matches the real thing.
     */
    private fun applyYPos(value: Int) {
        val overlay = overlayView ?: return
        overlay.y = screenHeight / 2f + value - overlayHeight(overlay) / 2f - rootTop()
        updateYPos(value)
    }

    private fun updateYPos(value: Int) {
        yPos.value = value
        binding.positionValue.text = getString(R.string.lockscreen_position_value, value)
    }

    private fun onTouch(view: View, motionEvent: MotionEvent) {
        when(motionEvent.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragOffset = motionEvent.rawY - view.y
            }
            MotionEvent.ACTION_MOVE -> {
                view.y = motionEvent.rawY - dragOffset
                val centre = view.y + overlayHeight(view) / 2f + rootTop()
                updateYPos((centre - screenHeight / 2f).roundToInt())
            }
        }
    }

    private fun setFullscreen(enabled: Boolean) {
        val window = requireActivity().window
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = if(enabled) {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }else{
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
            }
        }
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if(enabled){
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }else{
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onResume() {
        super.onResume()
        setFullscreen(true)
        binding.root.post { applyYPos(yPos.value) }
    }

    override fun onPause() {
        super.onPause()
        setFullscreen(false)
        //Allow saving after closing
        GlobalScope.launch {
            viewModel.commit(yPos.value)
        }
    }

}
