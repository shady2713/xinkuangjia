import { flushPromises, mount } from '@vue/test-utils';
import { createPinia, setActivePinia } from 'pinia';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { h, type SetupContext } from 'vue';

import { clearTokens, setLoginTokens } from '@/utils/token';

const mocks = vi.hoisted(() => ({
  routerReplace: vi.fn().mockResolvedValue(undefined),
  routeQuery: {} as Record<string, string>,
  message: { success: vi.fn(), warning: vi.fn(), error: vi.fn() },
  captchaEnabled: false,
  encryptPassword: vi.fn(async (p: string) => `sm2:${p}`),
  loginByPassword: vi.fn(),
  changeOwnPassword: vi.fn(),
  returnToLoginAfter: vi.fn(async (fn: () => Promise<boolean>) => fn()),
  getFilePageApi: vi.fn(),
  getPrivateFileContentApi: vi.fn(),
  deleteFileApi: vi.fn(),
  deleteFileListApi: vi.fn(),
  downloadBlob: vi.fn(),
  getUserPageApi: vi.fn(),
  getSimpleDeptListApi: vi.fn(),
  deleteUserApi: vi.fn(),
  updateUserStatusApi: vi.fn(),
  getRolePageApi: vi.fn(),
  deleteRoleApi: vi.fn(),
  loginBySms: vi.fn(),
  confirmCurrentSession: vi.fn().mockResolvedValue(true),
  passwordChangeRequired: false,
}));

vi.mock('vue-router', () => ({
  useRoute: () => ({ query: mocks.routeQuery }),
  useRouter: () => ({ replace: mocks.routerReplace, push: vi.fn() }),
}));

vi.mock('element-plus', () => ({
  ElMessage: mocks.message,
  ElMessageBox: { confirm: vi.fn().mockResolvedValue('confirm') },
}));

vi.mock('@/config/app', () => ({
  getAppConfig: () => ({ appTitle: 'Basic Framework', captchaEnabled: mocks.captchaEnabled }),
}));

vi.mock('@/utils/sm2', () => ({
  encryptPassword: mocks.encryptPassword,
}));

vi.mock('@/router', () => ({
  returnToLoginAfter: mocks.returnToLoginAfter,
}));

vi.mock('@/stores/user', () => ({
  useUserStore: () => ({
    get passwordChangeRequired() {
      return mocks.passwordChangeRequired;
    },
    loginByPassword: mocks.loginByPassword,
    changeOwnPassword: mocks.changeOwnPassword,
    loginBySms: mocks.loginBySms,
  }),
}));

vi.mock('@/api/file', () => ({
  getFilePageApi: mocks.getFilePageApi,
  getPrivateFileContentApi: mocks.getPrivateFileContentApi,
  deleteFileApi: mocks.deleteFileApi,
  deleteFileListApi: mocks.deleteFileListApi,
}));

vi.mock('@/utils/format', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/utils/format')>()),
  downloadBlob: mocks.downloadBlob,
}));

vi.mock('@/utils/confirm', () => ({
  confirmCurrentSession: mocks.confirmCurrentSession,
}));

vi.mock('@/api/system/user', () => ({
  getUserPageApi: mocks.getUserPageApi,
  deleteUserApi: mocks.deleteUserApi,
  deleteUserListApi: vi.fn(),
  createUserApi: vi.fn(),
  updateUserApi: vi.fn(),
  getUserApi: vi.fn(),
  updateUserStatusApi: mocks.updateUserStatusApi,
  resetUserPasswordApi: vi.fn(),
  exportUserApi: vi.fn(),
  importUserApi: vi.fn(),
  getImportUserTemplateApi: vi.fn(),
}));

vi.mock('@/api/system/dept', () => ({
  getSimpleDeptListApi: mocks.getSimpleDeptListApi,
}));

vi.mock('@/api/system/role', () => ({
  getRolePageApi: mocks.getRolePageApi,
  deleteRoleApi: mocks.deleteRoleApi,
  deleteRoleListApi: vi.fn(),
  createRoleApi: vi.fn(),
  updateRoleApi: vi.fn(),
  getRoleApi: vi.fn(),
  getSimpleRoleListApi: vi.fn().mockResolvedValue([]),
}));

vi.mock('@/api/system/menu', () => ({
  getSimpleMenuListApi: vi.fn().mockResolvedValue([]),
}));

vi.mock('@/api/system/permission', () => ({
  assignRoleDataScopeApi: vi.fn(),
  assignRoleMenuApi: vi.fn(),
  getRoleMenuListApi: vi.fn().mockResolvedValue([]),
  assignUserRoleApi: vi.fn(),
  getUserRoleListApi: vi.fn().mockResolvedValue([]),
}));

vi.mock('@/directives/permission', () => ({
  hasPermission: () => true,
}));

const ElFormStub = {
  setup(_: Record<string, unknown>, { slots, expose }: SetupContext) {
    expose({ validate: () => Promise.resolve(true), clearValidate: () => undefined, resetFields: () => undefined });
    return () => h('form', slots.default?.());
  },
};

const ElButtonStub = {
  emits: ['click'],
  setup(_: Record<string, unknown>, { emit, slots }: SetupContext) {
    return () => h('button', { type: 'button', onClick: () => emit('click') }, slots.default?.());
  },
};

const PassThroughStub = {
  setup(_: Record<string, unknown>, { slots }: SetupContext) {
    return () => h('div', slots.default?.());
  },
};

const ProTableStub = {
  props: {
    title: { type: String, default: '' },
    total: { type: Number, default: 0 },
  },
  setup(props: Record<string, unknown>, { slots }: SetupContext) {
    return () => h('section', { 'data-title': props.title, 'data-total': props.total }, [
      slots.search?.(),
      slots.toolbar?.(),
      slots.default?.({ size: 'default', tableHeight: 400, isColVisible: () => true }),
    ]);
  },
};

const baseStubs = {
  'router-link': true,
  'el-form': ElFormStub,
  'el-form-item': PassThroughStub,
  'el-input': PassThroughStub,
  'el-button': ElButtonStub,
  'el-card': PassThroughStub,
  'el-alert': PassThroughStub,
  'el-checkbox': PassThroughStub,
  'el-table': PassThroughStub,
  'el-table-column': true,
  'el-tree': PassThroughStub,
  'el-tree-select': true,
  'el-scrollbar': PassThroughStub,
  'el-select': PassThroughStub,
  'el-option': PassThroughStub,
  'el-tag': PassThroughStub,
  'el-switch': PassThroughStub,
  'el-radio-group': PassThroughStub,
  'el-radio': PassThroughStub,
  'el-input-number': PassThroughStub,
  'el-divider': PassThroughStub,
  'el-icon': PassThroughStub,
  ProTable: ProTableStub,
  FormDialog: PassThroughStub,
  TableAction: PassThroughStub,
  UploadField: PassThroughStub,
  DictTag: PassThroughStub,
};

const baseDirectives = {
  loading: () => undefined,
};

describe('core view component security and workflow checks', () => {
  beforeEach(() => {
    setActivePinia(createPinia());
    vi.clearAllMocks();
    clearTokens();
    mocks.routeQuery = {};
    mocks.captchaEnabled = false;
    mocks.passwordChangeRequired = false;
  });

  afterEach(() => {
    vi.restoreAllMocks();
    clearTokens();
  });

  it('LoginView encrypts password with SM2, blocks open redirect, and routes first-login to change-password', async () => {
    mocks.routeQuery = { platform: 'business', redirect: '//evil.example/phish' };
    mocks.loginByPassword.mockResolvedValue(undefined);
    const { default: LoginView } = await import('@/views/auth/LoginView.vue');
    const wrapper = mount(LoginView, {
      global: { stubs: { ...baseStubs, CaptchaVerify: PassThroughStub } },
    });

    const vm = wrapper.vm as unknown as {
      pwdForm: { username: string; password: string };
      handlePasswordSubmit: () => Promise<void>;
    };
    vm.pwdForm.username = '  bizadmin ';
    vm.pwdForm.password = 'Strong#Pass1';
    await vm.handlePasswordSubmit();
    await flushPromises();

    expect(mocks.encryptPassword).toHaveBeenCalledWith('Strong#Pass1');
    expect(mocks.loginByPassword).toHaveBeenCalledWith(
      { username: 'bizadmin', password: 'sm2:Strong#Pass1', captchaVerification: undefined },
      'business',
    );
    expect(mocks.routerReplace).toHaveBeenCalledWith('/dashboard');

    mocks.passwordChangeRequired = true;
    await vm.handlePasswordSubmit();
    await flushPromises();
    expect(mocks.routerReplace).toHaveBeenLastCalledWith('/profile/change-password');
  });

  it('ChangePasswordView requires an active session and triggers returnToLoginAfter on success', async () => {
    mocks.changeOwnPassword.mockResolvedValue(true);
    const { default: ChangePasswordView } = await import('@/views/profile/ChangePasswordView.vue');
    const wrapper = mount(ChangePasswordView, { global: { stubs: baseStubs } });
    const vm = wrapper.vm as unknown as {
      form: { oldPassword: string; newPassword: string; confirmPassword: string };
      handleSubmit: () => Promise<void>;
    };
    vm.form.oldPassword = 'Old#Pass1';
    vm.form.newPassword = 'New#Pass2';
    vm.form.confirmPassword = 'New#Pass2';

    // No active session -> no submission
    await vm.handleSubmit();
    expect(mocks.changeOwnPassword).not.toHaveBeenCalled();

    setLoginTokens('access-1', 'refresh-1', true);
    await vm.handleSubmit();
    await flushPromises();
    expect(mocks.returnToLoginAfter).toHaveBeenCalledTimes(1);
    expect(mocks.changeOwnPassword).toHaveBeenCalledWith(expect.any(String), 'Old#Pass1', 'New#Pass2');
    expect(mocks.message.success).toHaveBeenCalledWith('密码修改成功，请重新登录');
  });

  it('InfraFile view blocks javascript: preview URLs, opens safe https URLs, and streams private downloads', async () => {
    mocks.getFilePageApi.mockResolvedValue({ list: [], total: 0 });
    mocks.getPrivateFileContentApi.mockResolvedValue(new Blob(['pdf']));
    mocks.deleteFileApi.mockResolvedValue(true);
    const openSpy = vi.spyOn(window, 'open').mockImplementation(() => null);

    const { default: FileView } = await import('@/views/infra/file/index.vue');
    const wrapper = mount(FileView, {
      global: { directives: { ...baseDirectives, hasPermi: () => undefined }, stubs: baseStubs },
    });
    await flushPromises();
    expect(mocks.getFilePageApi).toHaveBeenCalledTimes(1);

    const vm = wrapper.vm as unknown as {
      handlePreview: (row: Record<string, unknown>) => Promise<void>;
      handleDelete: (row: Record<string, unknown>) => Promise<void>;
    };
    await vm.handlePreview({ id: '1', name: 'bad.html', url: 'javascript:alert(1)', privateFile: false });
    expect(openSpy).not.toHaveBeenCalled();
    expect(mocks.message.warning).toHaveBeenCalled();

    await vm.handlePreview({ id: '2', name: 'ok.png', url: 'https://cdn.example.test/ok.png', privateFile: false });
    expect(openSpy).toHaveBeenCalledWith('https://cdn.example.test/ok.png', '_blank', 'noopener,noreferrer');

    await vm.handlePreview({ id: '9007199254740993', name: 'secret.pdf', privateFile: true });
    expect(mocks.getPrivateFileContentApi).toHaveBeenCalledWith('9007199254740993');
    expect(mocks.downloadBlob).toHaveBeenCalledWith(expect.any(Blob), 'secret.pdf');

    await vm.handleDelete({ id: '9007199254740993' });
    expect(mocks.deleteFileApi).toHaveBeenCalledWith('9007199254740993');
  });

  it('SystemUser and SystemRole views load paginated records and preserve string snowflake IDs', async () => {
    mocks.getSimpleDeptListApi.mockResolvedValue([{ id: '10', name: '研发部', parentId: '0' }]);
    mocks.getUserPageApi.mockResolvedValue({
      list: [{ id: '9007199254740993', username: 'alice', nickname: 'Alice', status: 0 }],
      total: 1,
    });
    mocks.getRolePageApi.mockResolvedValue({
      list: [{ id: '9007199254740995', name: '审核员', code: 'auditor', status: 0 }],
      total: 1,
    });

    const { default: UserView } = await import('@/views/system/user/index.vue');
    const userWrapper = mount(UserView, {
      global: { directives: { ...baseDirectives, hasPermi: () => undefined }, stubs: baseStubs },
    });
    await flushPromises();
    expect(mocks.getSimpleDeptListApi).toHaveBeenCalledTimes(1);
    expect(mocks.getUserPageApi).toHaveBeenCalledTimes(1);
    const userVm = userWrapper.vm as unknown as {
      list: { id: string; username: string; status: number }[];
      handleStatusChange: (row: { id: string; username: string; status: number }, val: number) => Promise<void>;
      handleDelete: (row: { id: string; username: string }) => Promise<void>;
    };
    expect(userVm.list[0].id).toBe('9007199254740993');
    mocks.updateUserStatusApi.mockResolvedValue(true);
    mocks.deleteUserApi.mockResolvedValue(true);
    await userVm.handleStatusChange(userVm.list[0], 1);
    expect(mocks.updateUserStatusApi).toHaveBeenCalledWith('9007199254740993', 1);
    await userVm.handleDelete(userVm.list[0]);
    expect(mocks.deleteUserApi).toHaveBeenCalledWith('9007199254740993');

    const { default: RoleView } = await import('@/views/system/role/index.vue');
    const roleWrapper = mount(RoleView, {
      global: { directives: { ...baseDirectives, hasPermi: () => undefined }, stubs: baseStubs },
    });
    await flushPromises();
    expect(mocks.getRolePageApi).toHaveBeenCalledTimes(1);
    const roleVm = roleWrapper.vm as unknown as {
      list: { id: string; name: string }[];
      handleDelete: (row: { id: string; name: string }) => Promise<void>;
    };
    expect(roleVm.list[0].id).toBe('9007199254740995');
    mocks.deleteRoleApi.mockResolvedValue(true);
    await roleVm.handleDelete(roleVm.list[0]);
    expect(mocks.deleteRoleApi).toHaveBeenCalledWith('9007199254740995');
  });

  it('LoginView forwards captchaVerification and executes SMS login for business platform', async () => {
    mocks.routeQuery = { platform: 'business' };
    mocks.captchaEnabled = true;
    mocks.loginByPassword.mockResolvedValue(undefined);
    mocks.loginBySms.mockResolvedValue(undefined);
    const { default: LoginView } = await import('@/views/auth/LoginView.vue');
    const wrapper = mount(LoginView, {
      global: { stubs: { ...baseStubs, CaptchaVerify: PassThroughStub } },
    });
    const vm = wrapper.vm as unknown as {
      activeTab: string;
      pwdForm: { username: string; password: string };
      smsForm: { mobile: string; code: string };
      handleCaptchaSuccess: (payload: { captchaVerification: string }) => Promise<void>;
      handleSmsSubmit: () => Promise<void>;
    };
    vm.pwdForm.username = 'bizadmin';
    vm.pwdForm.password = 'Strong#Pass1';
    await vm.handleCaptchaSuccess({ captchaVerification: 'ticket-abc' });
    await flushPromises();
    expect(mocks.loginByPassword).toHaveBeenCalledWith(
      { username: 'bizadmin', password: 'sm2:Strong#Pass1', captchaVerification: 'ticket-abc' },
      'business',
    );

    vm.activeTab = 'sms';
    await flushPromises();
    vm.smsForm.mobile = '13800138000';
    vm.smsForm.code = '123456';
    await vm.handleSmsSubmit();
    await flushPromises();
    expect(mocks.loginBySms).toHaveBeenCalledWith({ mobile: '13800138000', code: '123456' });
  });
});
