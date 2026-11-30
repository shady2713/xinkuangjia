<script setup lang="ts">
import { ElMessage, type FormInstance, type FormRules } from 'element-plus';
import { computed, onMounted, reactive, ref } from 'vue';

import { notifyUnhandledError } from '@/api/request';
import {
  getUserProfileApi,
  updateUserProfileApi,
  type UserProfileResp,
} from '@/api/system/profile';
import UploadField from '@/components/UploadField.vue';
import {
  emailRule,
  FIELD_LIMITS,
  maxLenRule,
  mobileRule,
  PASSWORD_PLACEHOLDER,
  passwordComplexityRule,
  requiredRule,
} from '@/constants/validation';
import { returnToLoginAfter } from '@/router';
import { useUserStore } from '@/stores/user';
import { formatDateTime } from '@/utils/format';
import { encryptPassword } from '@/utils/sm2';
import { getSessionId } from '@/utils/token';

const userStore = useUserStore();
const loading = ref(false);
const savingBasic = ref(false);
const savingPwd = ref(false);
const profile = ref<UserProfileResp | null>(null);
const activeTab = ref<'basic' | 'password'>('basic');

const basicFormRef = ref<FormInstance>();
const basicForm = reactive({
  nickname: '',
  mobile: '',
  email: '',
  sex: 1,
  avatar: '',
  currentPassword: '',
});
const mobileChanged = computed(
  () => basicForm.mobile.trim() !== (profile.value?.mobile?.trim() || ''),
);
const basicRules: FormRules = {
  nickname: [
    requiredRule('用户昵称'),
    maxLenRule('用户昵称', FIELD_LIMITS.NICKNAME),
  ],
  mobile: [mobileRule()],
  email: [emailRule(), maxLenRule('邮箱', FIELD_LIMITS.EMAIL)],
  currentPassword: [
    {
      validator: (_r, v, cb) => {
        if (mobileChanged.value && !String(v || '').trim()) {
          cb(new Error('变更绑定手机号必须输入当前密码'));
        } else {
          cb();
        }
      },
      trigger: 'blur',
    },
  ],
};

const pwdFormRef = ref<FormInstance>();
const pwdForm = reactive({
  oldPassword: '',
  newPassword: '',
  confirmPassword: '',
});
const pwdRules: FormRules = {
  oldPassword: [requiredRule('当前密码')],
  newPassword: [requiredRule('新密码'), passwordComplexityRule()],
  confirmPassword: [
    requiredRule('确认新密码'),
    {
      validator: (_r, v, cb) => {
        if (v !== pwdForm.newPassword) cb(new Error('两次输入的密码不一致'));
        else cb();
      },
      trigger: 'blur',
    },
  ],
};

async function loadProfile() {
  loading.value = true;
  try {
    const res = await getUserProfileApi();
    profile.value = res;
    basicForm.nickname = res.nickname || '';
    basicForm.mobile = res.mobile || '';
    basicForm.email = res.email || '';
    basicForm.sex = res.sex ?? 1;
    basicForm.avatar = res.avatar || '';
    basicForm.currentPassword = '';
  } catch (error) {
    notifyUnhandledError(error);
  } finally {
    loading.value = false;
  }
}

async function handleSaveBasic() {
  const valid = await basicFormRef.value?.validate().catch(() => false);
  if (!valid) return;
  savingBasic.value = true;
  try {
    const encryptedCurrentPassword = mobileChanged.value
      ? await encryptPassword(basicForm.currentPassword)
      : undefined;
    await updateUserProfileApi({
      nickname: basicForm.nickname.trim(),
      mobile: basicForm.mobile.trim(),
      email: basicForm.email.trim(),
      sex: basicForm.sex,
      avatar: basicForm.avatar.trim(),
      ...(encryptedCurrentPassword ? { currentPassword: encryptedCurrentPassword } : {}),
    });
    basicForm.currentPassword = '';
    ElMessage.success('个人资料已更新');
    await loadProfile();
    await userStore.refreshUserInfo();
  } catch (error) {
    notifyUnhandledError(error);
  } finally {
    savingBasic.value = false;
  }
}

async function handleAvatarUploaded(url: string) {
  // A private upload has no public URL; never replace or clear the saved avatar with it.
  if (!url) return;
  const previousAvatar = profile.value?.avatar || '';
  try {
    await updateUserProfileApi({
      nickname: basicForm.nickname.trim() || profile.value?.nickname || '',
      avatar: url,
    });
    basicForm.avatar = url;
    ElMessage.success('头像已更新');
    await loadProfile();
    await userStore.refreshUserInfo();
  } catch (error) {
    basicForm.avatar = previousAvatar;
    notifyUnhandledError(error);
  }
}

async function handleSavePassword() {
  const owner = getSessionId();
  if (!owner) return;
  const valid = await pwdFormRef.value?.validate().catch(() => false);
  if (!valid || getSessionId() !== owner) return;
  savingPwd.value = true;
  try {
    const changed = await returnToLoginAfter(
      () => userStore.changeOwnPassword(owner, pwdForm.oldPassword, pwdForm.newPassword),
    );
    if (!changed) return;
    ElMessage.success('密码修改成功，请重新登录');
  } catch (error) {
    notifyUnhandledError(error);
  } finally {
    savingPwd.value = false;
  }
}

onMounted(() => {
  void loadProfile();
});
</script>

<template>
  <el-row v-loading="loading" :gutter="16">
    <el-col :xs="24" :md="9" class="mb-4 md:mb-0">
      <el-card shadow="never">
        <template #header>
          <span class="font-semibold text-[#18181b]">个人信息</span>
        </template>
        <div class="mb-5 flex flex-col items-center">
          <UploadField
            v-model="basicForm.avatar"
            require-public-url
            :show-success-toast="false"
            mode="image"
            :cropper="true"
            :aspect-ratio="1"
            directory="avatar"
            tip="点击更换头像（支持裁剪）"
            @uploaded="handleAvatarUploaded"
          />
        </div>
        <el-descriptions :column="1" border size="small">
          <el-descriptions-item label="用户账号">
            {{ profile?.username || '-' }}
          </el-descriptions-item>
          <el-descriptions-item label="用户昵称">
            {{ profile?.nickname || '-' }}
          </el-descriptions-item>
          <el-descriptions-item label="手机号码">
            {{ profile?.mobile || '-' }}
          </el-descriptions-item>
          <el-descriptions-item label="用户邮箱">
            {{ profile?.email || '-' }}
          </el-descriptions-item>
          <el-descriptions-item label="所属部门">
            {{ profile?.dept?.name || '-' }}
          </el-descriptions-item>
          <el-descriptions-item label="所属角色">
            {{ profile?.roles?.map((r) => r.name).join('、') || '-' }}
          </el-descriptions-item>
          <el-descriptions-item label="创建时间">
            {{ formatDateTime(profile?.createTime) }}
          </el-descriptions-item>
          <el-descriptions-item label="最近登录">
            {{ formatDateTime(profile?.loginDate) }}
          </el-descriptions-item>
        </el-descriptions>
      </el-card>
    </el-col>

    <el-col :xs="24" :md="15">
      <el-card shadow="never">
        <el-tabs v-model="activeTab">
          <el-tab-pane label="基本资料" name="basic">
            <el-form
              ref="basicFormRef"
              :model="basicForm"
              :rules="basicRules"
              label-width="90px"
              class="mt-3 max-w-[480px]"
            >
              <el-form-item label="用户昵称" prop="nickname">
                <el-input
                  v-model="basicForm.nickname"
                  :maxlength="FIELD_LIMITS.NICKNAME"
                  placeholder="请输入用户昵称"
                />
              </el-form-item>
              <el-form-item label="手机号码" prop="mobile">
                <el-input
                  v-model="basicForm.mobile"
                  :maxlength="FIELD_LIMITS.MOBILE"
                  placeholder="请输入 11 位手机号码"
                />
              </el-form-item>
              <el-form-item v-if="mobileChanged" label="当前密码" prop="currentPassword">
                <el-input
                  v-model="basicForm.currentPassword"
                  type="password"
                  show-password
                  :maxlength="FIELD_LIMITS.PASSWORD_MAX"
                  placeholder="变更手机号需验证当前密码"
                />
              </el-form-item>
              <el-form-item label="用户邮箱" prop="email">
                <el-input
                  v-model="basicForm.email"
                  :maxlength="FIELD_LIMITS.EMAIL"
                  placeholder="请输入常用邮箱地址"
                />
              </el-form-item>
              <el-form-item label="性别">
                <el-radio-group v-model="basicForm.sex">
                  <el-radio :value="1">男</el-radio>
                  <el-radio :value="2">女</el-radio>
                </el-radio-group>
              </el-form-item>
              <el-form-item>
                <el-button type="primary" :loading="savingBasic" @click="handleSaveBasic">
                  保存修改
                </el-button>
              </el-form-item>
            </el-form>
          </el-tab-pane>

          <el-tab-pane label="修改密码" name="password">
            <el-form
              ref="pwdFormRef"
              :model="pwdForm"
              :rules="pwdRules"
              label-width="90px"
              class="mt-3 max-w-[480px]"
            >
              <el-form-item label="当前密码" prop="oldPassword">
                <el-input
                  v-model="pwdForm.oldPassword"
                  type="password"
                  show-password
                  :maxlength="FIELD_LIMITS.PASSWORD_MAX"
                  placeholder="请输入当前密码"
                />
              </el-form-item>
              <el-form-item label="新密码" prop="newPassword">
                <el-input
                  v-model="pwdForm.newPassword"
                  type="password"
                  show-password
                  :maxlength="FIELD_LIMITS.PASSWORD_MAX"
                  :placeholder="PASSWORD_PLACEHOLDER"
                />
              </el-form-item>
              <el-form-item label="确认新密码" prop="confirmPassword">
                <el-input
                  v-model="pwdForm.confirmPassword"
                  type="password"
                  show-password
                  :maxlength="FIELD_LIMITS.PASSWORD_MAX"
                  placeholder="请再次输入新密码"
                />
              </el-form-item>
              <el-form-item>
                <el-button type="primary" :loading="savingPwd" @click="handleSavePassword">
                  修改密码
                </el-button>
              </el-form-item>
            </el-form>
          </el-tab-pane>
        </el-tabs>
      </el-card>
    </el-col>
  </el-row>
</template>
