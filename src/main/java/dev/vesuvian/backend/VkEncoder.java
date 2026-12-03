package dev.vesuvian.backend;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.buffers.GpuFence;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.GpuQuery;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import dev.vesuvian.vk.Gfx;
import net.minecraft.util.ARGB;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import java.nio.ByteBuffer;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.function.Supplier;

import static dev.vesuvian.vk.VkCheck.check;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK12.vkResetQueryPool;
import static org.lwjgl.vulkan.VK13.*;

public final class VkEncoder implements CommandEncoder {
	final VkGpuDevice device;
	final Gfx gfx;
	private boolean inPass;
	private boolean open;
	private VkTextureView openColor, openDepth;
	private VkTextureView[] openColors;
	private boolean transferDirty;
	private boolean workSinceTransfer = true;
	private VkTexture presentSource;
	public int draws, lastFrameDraws;

	VkEncoder(VkGpuDevice device) {
		this.device = device;
		this.gfx = device.gfx;
		gfx.endRendering = this::endRendering;
	}

	public void endRendering() {
		if (!open) return;
		open = false;
		openColor = openDepth = null;
		openColors = null;
		vkCmdEndRendering(gfx.cmd());
	}

	public VkCommandBuffer ensureRendering(VkTextureView color, @Nullable VkTextureView depth, OptionalInt clearColor, OptionalDouble clearDepth) {
		boolean clears = clearColor.isPresent() || clearDepth.isPresent();
		if (open && !clears && openColors == null && openColor == color && (openDepth == depth || depth == null)) return gfx.cmd();
		endRendering();
		flushTransfers();
		if (color.tex.clearPending() && color.baseMipLevel() == 0 && clearColor.isEmpty()) clearColor = OptionalInt.of(color.tex.clearColor());
		if (depth != null && depth.tex.clearPending() && clearDepth.isEmpty()) clearDepth = OptionalDouble.of(depth.tex.clearDepth());
		color.tex.transition(VkTexture.State.COLOR);
		if (depth != null) depth.tex.transition(VkTexture.State.DEPTH);
		VkCommandBuffer cmd = gfx.cmd();
		int w = color.getWidth(0), h = color.getHeight(0);
		if (depth != null) {
			w = Math.min(w, depth.getWidth(0));
			h = Math.min(h, depth.getHeight(0));
		}
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkRenderingAttachmentInfo.Buffer ca = VkRenderingAttachmentInfo.calloc(1, stack);
			ca.get(0).sType$Default().imageView(color.attachment()).imageLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL)
					.loadOp(clearColor.isPresent() ? VK_ATTACHMENT_LOAD_OP_CLEAR : VK_ATTACHMENT_LOAD_OP_LOAD).storeOp(VK_ATTACHMENT_STORE_OP_STORE);
			if (clearColor.isPresent()) {
				if (color.tex.clearFloats() != null && color.tex.clearPending()) {
					float[] f = color.tex.clearFloats();
					ca.get(0).clearValue().color().float32(0, f[0]).float32(1, f[1]).float32(2, f[2]).float32(3, f[3]);
				} else color(ca.get(0).clearValue().color(), clearColor.getAsInt());
			}
			VkRenderingInfo ri = VkRenderingInfo.calloc(stack).sType$Default().layerCount(1).pColorAttachments(ca);
			ri.renderArea().extent().set(w, h);
			if (depth != null) {
				VkRenderingAttachmentInfo da = VkRenderingAttachmentInfo.calloc(stack).sType$Default().imageView(depth.attachment())
						.imageLayout(VK_IMAGE_LAYOUT_DEPTH_ATTACHMENT_OPTIMAL)
						.loadOp(clearDepth.isPresent() ? VK_ATTACHMENT_LOAD_OP_CLEAR : VK_ATTACHMENT_LOAD_OP_LOAD).storeOp(VK_ATTACHMENT_STORE_OP_STORE);
				if (clearDepth.isPresent()) da.clearValue().depthStencil().depth((float) clearDepth.getAsDouble());
				ri.pDepthAttachment(da);
			}
			vkCmdBeginRendering(cmd, ri);
			VkViewport.Buffer vp = VkViewport.calloc(1, stack);
			vp.get(0).set(0, 0, color.getWidth(0), color.getHeight(0), 0, 1);
			vkCmdSetViewport(cmd, 0, vp);
			VkRect2D.Buffer sc = VkRect2D.calloc(1, stack);
			sc.get(0).extent().set(w, h);
			vkCmdSetScissor(cmd, 0, sc);
		}
		color.tex.clearApplied();
		if (depth != null) depth.tex.clearApplied();
		open = true;
		openColor = color;
		openDepth = depth;
		workSinceTransfer = true;
		gfx.epoch++;
		return cmd;
	}

	public boolean isOpen(VkTextureView[] colors, @Nullable VkTextureView depth) {
		return open && openColors != null && openDepth == depth && java.util.Arrays.equals(openColors, colors);
	}

	public VkCommandBuffer ensureRendering(VkTextureView[] colors, @Nullable VkTextureView depth) {
		if (open && openColors != null && openDepth == depth && java.util.Arrays.equals(openColors, colors)) return gfx.cmd();
		endRendering();
		flushTransfers();
		for (VkTextureView c : colors) c.tex.transition(VkTexture.State.COLOR);
		if (depth != null) depth.tex.transition(VkTexture.State.DEPTH);
		VkCommandBuffer cmd = gfx.cmd();
		VkTextureView first = colors.length > 0 ? colors[0] : depth;
		int w = first.getWidth(0), h = first.getHeight(0);
		for (VkTextureView c : colors) {
			w = Math.min(w, c.getWidth(0));
			h = Math.min(h, c.getHeight(0));
		}
		if (depth != null) {
			w = Math.min(w, depth.getWidth(0));
			h = Math.min(h, depth.getHeight(0));
		}
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkRenderingAttachmentInfo.Buffer ca = VkRenderingAttachmentInfo.calloc(colors.length, stack);
			for (int i = 0; i < colors.length; i++) {
				VkTextureView c = colors[i];
				boolean clear = c.tex.clearPending();
				ca.get(i).sType$Default().imageView(c.attachment()).imageLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL)
						.loadOp(clear ? VK_ATTACHMENT_LOAD_OP_CLEAR : VK_ATTACHMENT_LOAD_OP_LOAD).storeOp(VK_ATTACHMENT_STORE_OP_STORE);
				if (clear) {
					float[] f = c.tex.clearFloats();
					if (f != null) ca.get(i).clearValue().color().float32(0, f[0]).float32(1, f[1]).float32(2, f[2]).float32(3, f[3]);
					else color(ca.get(i).clearValue().color(), c.tex.clearColor());
				}
			}
			VkRenderingInfo ri = VkRenderingInfo.calloc(stack).sType$Default().layerCount(1).pColorAttachments(ca);
			ri.renderArea().extent().set(w, h);
			if (depth != null) {
				boolean clear = depth.tex.clearPending();
				VkRenderingAttachmentInfo da = VkRenderingAttachmentInfo.calloc(stack).sType$Default().imageView(depth.attachment())
						.imageLayout(VK_IMAGE_LAYOUT_DEPTH_ATTACHMENT_OPTIMAL)
						.loadOp(clear ? VK_ATTACHMENT_LOAD_OP_CLEAR : VK_ATTACHMENT_LOAD_OP_LOAD).storeOp(VK_ATTACHMENT_STORE_OP_STORE);
				if (clear) da.clearValue().depthStencil().depth(depth.tex.clearDepth());
				ri.pDepthAttachment(da);
			}
			vkCmdBeginRendering(cmd, ri);
			VkViewport.Buffer vp = VkViewport.calloc(1, stack);
			vp.get(0).set(0, 0, w, h, 0, 1);
			vkCmdSetViewport(cmd, 0, vp);
			VkRect2D.Buffer sc = VkRect2D.calloc(1, stack);
			sc.get(0).extent().set(w, h);
			vkCmdSetScissor(cmd, 0, sc);
		}
		for (VkTextureView c : colors) c.tex.clearApplied();
		if (depth != null) depth.tex.clearApplied();
		open = true;
		openColors = colors.clone();
		openColor = colors.length > 0 ? colors[0] : null;
		openDepth = depth;
		workSinceTransfer = true;
		gfx.epoch++;
		return cmd;
	}

	private static void color(VkClearColorValue c, int argb) {
		c.float32(0, ARGB.redFloat(argb)).float32(1, ARGB.greenFloat(argb)).float32(2, ARGB.blueFloat(argb)).float32(3, ARGB.alphaFloat(argb));
	}

	public void flushTransfers() {
		if (!transferDirty) return;
		transferDirty = false;
		gfx.memoryBarrier(VK_PIPELINE_STAGE_2_ALL_TRANSFER_BIT, VK_ACCESS_2_TRANSFER_WRITE_BIT,
				VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT, VK_ACCESS_2_MEMORY_READ_BIT | VK_ACCESS_2_MEMORY_WRITE_BIT);
	}

	public VkCommandBuffer beginTransfer() {
		VkCommandBuffer cmd = gfx.outside();
		if (workSinceTransfer || transferDirty) {
			gfx.memoryBarrier(VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT, VK_ACCESS_2_MEMORY_WRITE_BIT,
					VK_PIPELINE_STAGE_2_ALL_TRANSFER_BIT, VK_ACCESS_2_TRANSFER_READ_BIT | VK_ACCESS_2_TRANSFER_WRITE_BIT);
		}
		workSinceTransfer = false;
		transferDirty = true;
		return cmd;
	}

	public void markWork() {
		workSinceTransfer = true;
	}

	private void notInPass() {
		if (inPass) throw new IllegalStateException("Close the existing render pass before performing additional commands");
	}

	@Override
	public RenderPass createRenderPass(Supplier<String> label, GpuTextureView color, OptionalInt clearColor) {
		return createRenderPass(label, color, clearColor, null, OptionalDouble.empty());
	}

	@Override
	public RenderPass createRenderPass(Supplier<String> label, GpuTextureView color, OptionalInt clearColor, @Nullable GpuTextureView depth, OptionalDouble clearDepth) {
		notInPass();
		if (color.isClosed()) throw new IllegalStateException("Color texture is closed");
		if (depth != null && depth.isClosed()) throw new IllegalStateException("Depth texture is closed");
		inPass = true;
		if (clearColor.isPresent() || clearDepth.isPresent()) endRendering();
		return new VkPass(this, (VkTextureView) color, (VkTextureView) depth, clearColor, depth == null ? OptionalDouble.empty() : clearDepth);
	}

	void passClosed() {
		inPass = false;
	}

	int openDepthFormat() {
		return openDepth == null ? 0 : openDepth.tex.vkFormat;
	}

	private void clearColorImage(VkTexture t, int argb) {
		if (open && (openColor != null && openColor.tex == t || openColors != null && java.util.Arrays.stream(openColors).anyMatch(v -> v.tex == t))) endRendering();
		t.deferClear(argb, 0);
	}

	private void clearDepthImage(VkTexture t, double depth) {
		if (open && openDepth != null && openDepth.tex == t) {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				VkClearAttachment.Buffer a = VkClearAttachment.calloc(1, stack);
				a.get(0).aspectMask(VK_IMAGE_ASPECT_DEPTH_BIT);
				a.get(0).clearValue().depthStencil().depth((float) depth);
				VkClearRect.Buffer r = VkClearRect.calloc(1, stack);
				r.get(0).layerCount(1);
				r.get(0).rect().extent().set(openColor == null ? t.getWidth(0) : Math.min(t.getWidth(0), openColor.getWidth(0)), openColor == null ? t.getHeight(0) : Math.min(t.getHeight(0), openColor.getHeight(0)));
				vkCmdClearAttachments(gfx.cmd(), a, r);
			}
			return;
		}
		t.deferClear(0, depth);
	}

	@Override
	public void clearColorTexture(GpuTexture t, int argb) {
		notInPass();
		clearColorImage((VkTexture) t, argb);
	}

	@Override
	public void clearColorAndDepthTextures(GpuTexture color, int argb, GpuTexture depth, double d) {
		notInPass();
		clearColorImage((VkTexture) color, argb);
		clearDepthImage((VkTexture) depth, d);
	}

	@Override
	public void clearColorAndDepthTextures(GpuTexture color, int argb, GpuTexture depth, double d, int x, int y, int w, int h) {
		notInPass();
		VkTextureView cv = new VkTextureView((VkTexture) color, 0, 1), dv = new VkTextureView((VkTexture) depth, 0, 1);
		VkCommandBuffer cmd = ensureRendering(cv, dv, OptionalInt.empty(), OptionalDouble.empty());
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkClearAttachment.Buffer a = VkClearAttachment.calloc(2, stack);
			a.get(0).aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).colorAttachment(0);
			color(a.get(0).clearValue().color(), argb);
			a.get(1).aspectMask(VK_IMAGE_ASPECT_DEPTH_BIT);
			a.get(1).clearValue().depthStencil().depth((float) d);
			VkClearRect.Buffer r = VkClearRect.calloc(1, stack);
			r.get(0).layerCount(1);
			r.get(0).rect().offset().set(x, y);
			r.get(0).rect().extent().set(w, h);
			vkCmdClearAttachments(cmd, a, r);
		}
		endRendering();
		cv.close();
		dv.close();
	}

	@Override
	public void clearDepthTexture(GpuTexture t, double d) {
		notInPass();
		clearDepthImage((VkTexture) t, d);
	}

	@Override
	public void writeToBuffer(GpuBufferSlice slice, ByteBuffer data) {
		notInPass();
		if (data.remaining() > slice.length()) throw new IllegalArgumentException("Data does not fit the slice");
		upload((VkGpuBuffer) slice.buffer(), slice.offset(), MemoryUtil.memAddress(data), data.remaining());
	}

	void upload(VkGpuBuffer dst, long dstOffset, long src, long size) {
		long done = 0, max = gfx.staging.maxAllocation();
		while (done < size) {
			long n = Math.min(size - done, max);
			long so = gfx.staging.allocate(n, 16);
			MemoryUtil.memCopy(src + done, gfx.staging.pointer(so), n);
			VkCommandBuffer cmd = beginTransfer();
			try (MemoryStack stack = MemoryStack.stackPush()) {
				VkBufferCopy.Buffer c = VkBufferCopy.malloc(1, stack);
				c.get(0).set(so, dst.base + dstOffset + done, n);
				vkCmdCopyBuffer(cmd, gfx.staging.handle(), dst.handle, c);
			}
			done += n;
		}
	}

	@Override
	public GpuBuffer.MappedView mapBuffer(GpuBuffer buffer, boolean read, boolean write) {
		return mapBuffer(buffer.slice(), read, write);
	}

	@Override
	public GpuBuffer.MappedView mapBuffer(GpuBufferSlice slice, boolean read, boolean write) {
		VkGpuBuffer b = (VkGpuBuffer) slice.buffer();
		if (b.mapped() == 0) throw new IllegalStateException("Buffer is not mappable");
		ByteBuffer data = b.map(slice.offset(), slice.length());
		return new GpuBuffer.MappedView() {
			@Override
			public ByteBuffer data() {
				return data;
			}

			@Override
			public void close() {
			}
		};
	}

	@Override
	public void copyToBuffer(GpuBufferSlice from, GpuBufferSlice to) {
		notInPass();
		VkGpuBuffer a = (VkGpuBuffer) from.buffer(), b = (VkGpuBuffer) to.buffer();
		VkCommandBuffer cmd = beginTransfer();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkBufferCopy.Buffer c = VkBufferCopy.malloc(1, stack);
			c.get(0).set(a.base + from.offset(), b.base + to.offset(), from.length());
			vkCmdCopyBuffer(cmd, a.handle, b.handle, c);
		}
	}

	@Override
	public void writeToTexture(GpuTexture t, NativeImage image) {
		writeToTexture(t, image, 0, 0, 0, 0, t.getWidth(0), t.getHeight(0), 0, 0);
	}

	@Override
	public void writeToTexture(GpuTexture t, NativeImage image, int mip, int layer, int x, int y, int w, int h, int srcX, int srcY) {
		if (srcX + w > image.getWidth() || srcY + h > image.getHeight()) throw new IllegalArgumentException("Copy source is too small");
		int comps = image.format().components();
		long row = (long) image.getWidth() * comps;
		writeTexture((VkTexture) t, image.getPointer() + srcY * row + (long) srcX * comps, row, comps, mip, layer, x, y, w, h);
	}

	@Override
	public void writeToTexture(GpuTexture t, ByteBuffer data, NativeImage.Format format, int mip, int layer, int x, int y, int w, int h) {
		int comps = format.components();
		if ((long) w * h * comps > data.remaining()) throw new IllegalArgumentException("Copy would overrun the source buffer");
		writeTexture((VkTexture) t, MemoryUtil.memAddress(data), (long) w * comps, comps, mip, layer, x, y, w, h);
	}

	private void writeTexture(VkTexture t, long src, long srcRow, int comps, int mip, int layer, int x, int y, int w, int h) {
		notInPass();
		if (w <= 0 || h <= 0 || mip >= t.realMips) return;
		int texel = t.getFormat().pixelSize();
		long row = (long) w * texel;
		int maxRows = (int) Math.min(h, gfx.staging.maxAllocation() / row);
		for (int done = 0; done < h; done += maxRows) {
			int rows = Math.min(maxRows, h - done);
			long so = gfx.staging.allocate(row * rows, 16);
			long dst = gfx.staging.pointer(so);
			for (int r = 0; r < rows; r++) {
				long s = src + (done + r) * srcRow, d = dst + r * row;
				if (comps == texel) {
					MemoryUtil.memCopy(s, d, row);
				} else {
					for (int i = 0; i < w; i++) {
						for (int c = 0; c < texel; c++) {
							byte v = c < comps ? MemoryUtil.memGetByte(s + (long) i * comps + c) : c == 3 ? (byte) 255 : 0;
							MemoryUtil.memPutByte(d + (long) i * texel + c, v);
						}
					}
				}
			}
			t.transition(VkTexture.State.COPY_DST);
			try (MemoryStack stack = MemoryStack.stackPush()) {
				VkBufferImageCopy.Buffer c = VkBufferImageCopy.calloc(1, stack);
				c.get(0).bufferOffset(so);
				c.get(0).imageSubresource().aspectMask(t.aspect).mipLevel(mip).baseArrayLayer(layer).layerCount(1);
				c.get(0).imageOffset().set(x, y + done, 0);
				c.get(0).imageExtent().set(w, rows, 1);
				vkCmdCopyBufferToImage(gfx.outside(), gfx.staging.handle(), t.handle(), VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, c);
			}
		}
	}

	@Override
	public void copyTextureToBuffer(GpuTexture t, GpuBuffer buffer, long offset, Runnable done, int mip) {
		copyTextureToBuffer(t, buffer, offset, done, mip, 0, 0, t.getWidth(mip), t.getHeight(mip));
	}

	@Override
	public void copyTextureToBuffer(GpuTexture texture, GpuBuffer buffer, long offset, Runnable done, int mip, int x, int y, int w, int h) {
		notInPass();
		VkTexture t = (VkTexture) texture;
		VkGpuBuffer b = (VkGpuBuffer) buffer;
		t.transition(VkTexture.State.COPY_SRC);
		VkCommandBuffer cmd = beginTransfer();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkBufferImageCopy.Buffer c = VkBufferImageCopy.calloc(1, stack);
			c.get(0).bufferOffset(b.base + offset);
			c.get(0).imageSubresource().aspectMask(t.aspect).mipLevel(mip).layerCount(1);
			c.get(0).imageOffset().set(x, y, 0);
			c.get(0).imageExtent().set(w, h, 1);
			vkCmdCopyImageToBuffer(cmd, t.handle(), VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, b.handle, c);
		}
		gfx.memoryBarrier(VK_PIPELINE_STAGE_2_ALL_TRANSFER_BIT, VK_ACCESS_2_TRANSFER_WRITE_BIT, VK_PIPELINE_STAGE_2_HOST_BIT, VK_ACCESS_2_HOST_READ_BIT);
		RenderSystem.queueFencedTask(done);
	}

	@Override
	public void copyTextureToTexture(GpuTexture from, GpuTexture to, int mip, int dstX, int dstY, int srcX, int srcY, int w, int h) {
		notInPass();
		VkTexture a = (VkTexture) from, b = (VkTexture) to;
		a.transition(VkTexture.State.COPY_SRC);
		b.transition(VkTexture.State.COPY_DST);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkImageCopy.Buffer c = VkImageCopy.calloc(1, stack);
			c.get(0).srcSubresource().aspectMask(a.aspect).mipLevel(mip).layerCount(1);
			c.get(0).dstSubresource().aspectMask(b.aspect).mipLevel(mip).layerCount(1);
			c.get(0).srcOffset().set(srcX, srcY, 0);
			c.get(0).dstOffset().set(dstX, dstY, 0);
			c.get(0).extent().set(w, h, 1);
			vkCmdCopyImage(gfx.outside(), a.handle(), VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, b.handle(), VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, c);
		}
	}

	@Override
	public void presentTexture(GpuTextureView view) {
		notInPass();
		presentSource = ((VkTextureView) view).tex;
	}

	public void swap() {
		dev.vesuvian.vk.Prof.mark("after gui");
		VkTexture t = presentSource;
		presentSource = null;
		if (t != null && !t.isClosed()) {
			t.transition(VkTexture.State.COPY_SRC);
			gfx.endFrame(t.handle(), t.getWidth(0), t.getHeight(0));
		} else {
			gfx.endFrame(0, 0, 0);
		}
		device.frameEnded();
		dev.vesuvian.entity.InstanceBatcher.frameEnded();
		dev.vesuvian.config.DebugOverlay.frame();
		lastFrameDraws = draws;
		draws = 0;
		workSinceTransfer = true;
	}

	@Override
	public GpuFence createFence() {
		long value = gfx.recording() ? gfx.pending() : gfx.pending() - 1;
		return new GpuFence() {
			@Override
			public void close() {
			}

			@Override
			public boolean awaitCompletion(long timeout) {
				if (value >= gfx.pending()) {
					if (timeout == 0) return false;
					gfx.flush();
				}
				return gfx.wait(value, timeout);
			}
		};
	}

	@Override
	public GpuQuery timerQueryBegin() {
		return new TimerQuery();
	}

	@Override
	public void timerQueryEnd(GpuQuery query) {
		((TimerQuery) query).end();
	}

	private final class TimerQuery implements GpuQuery {
		private final long pool;
		private long value = Long.MAX_VALUE;
		private OptionalLong result = OptionalLong.empty();
		private boolean closed;

		TimerQuery() {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				var lp = stack.mallocLong(1);
				check(vkCreateQueryPool(gfx.ctx.device, VkQueryPoolCreateInfo.calloc(stack).sType$Default().queryType(VK_QUERY_TYPE_TIMESTAMP).queryCount(2), null, lp), "vkCreateQueryPool");
				pool = lp.get(0);
			}
			vkResetQueryPool(gfx.ctx.device, pool, 0, 2);
			vkCmdWriteTimestamp2(gfx.cmd(), VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT, pool, 0);
		}

		void end() {
			vkCmdWriteTimestamp2(gfx.cmd(), VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT, pool, 1);
			value = gfx.pending();
		}

		@Override
		public OptionalLong getValue() {
			if (result.isEmpty() && value <= gfx.completed()) {
				try (MemoryStack stack = MemoryStack.stackPush()) {
					var t = stack.mallocLong(2);
					if (vkGetQueryPoolResults(gfx.ctx.device, pool, 0, 2, t, 8, VK_QUERY_RESULT_64_BIT) == VK_SUCCESS) {
						result = OptionalLong.of((long) ((t.get(1) - t.get(0)) * (double) gfx.ctx.timestampPeriod));
					}
				}
			}
			return result;
		}

		@Override
		public void close() {
			if (closed) return;
			closed = true;
			gfx.defer(() -> vkDestroyQueryPool(gfx.ctx.device, pool, null));
		}
	}
}
